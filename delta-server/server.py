import argparse
import base64
import hashlib
import json
import re
import secrets
import sqlite3
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from queue import Empty, LifoQueue
from threading import BoundedSemaphore


MAX_SCHEMATIC = 12 * 1024 * 1024
MAX_BODY = 18 * 1024 * 1024
MAX_CONTROL_BODY = 16384
MAX_CONNECTIONS = 16
NICK = re.compile(r"[A-Za-z0-9_]{3,16}\Z")
TOKEN = re.compile(r"[a-f0-9]{64}\Z")
CHALLENGE = re.compile(r"[a-f0-9]{40}\Z")
APPROVAL_CODE = re.compile(r"[a-f0-9]{12}\Z")
IDENTIFIER = re.compile(r"[a-z0-9_.-]+:[a-z0-9_./-]+\Z")
MODERATION = ("allow", "approve", "block", "unblock")
ADMIN_ACTIONS = frozenset("admin_" + action for action in (*MODERATION, "list"))
PROJECT_MUTATIONS = frozenset(("publish", "assign", "deliver", "deliver_storage", "correct_delivery", "build", "point_add",
                               "point_remove", "project_edit", "project_delete"))
READ_ACTIONS = frozenset(("list", "details", "storage_details", "download", "admin_list"))
ACTIONS = ADMIN_ACTIONS | PROJECT_MUTATIONS | READ_ACTIONS | {"begin", "join"}


class Problem(Exception):
    def __init__(self, status, code):
        self.status = status
        self.code = code


@contextmanager
def database(path, write=False, pool=None):
    if pool is None:
        db = connect(path)
    else:
        try:
            db = pool.get(timeout=8)
        except Empty:
            raise Problem(503, "storage_unavailable")
    try:
        with db:
            db.execute("BEGIN IMMEDIATE" if write else "BEGIN")
            yield db
    finally:
        if pool is None:
            db.close()
        else:
            pool.put(db)


def connect(path):
    db = sqlite3.connect(path, timeout=8, check_same_thread=False)
    db.row_factory = sqlite3.Row
    db.execute("PRAGMA foreign_keys=ON")
    return db


def bootstrap(path):
    path.parent.mkdir(parents=True, exist_ok=True)
    db = sqlite3.connect(path)
    try:
        db.execute("PRAGMA journal_mode=WAL")
        db.executescript("""
            CREATE TABLE IF NOT EXISTS settings (id INTEGER PRIMARY KEY CHECK (id=1), mode TEXT NOT NULL);
            CREATE TABLE IF NOT EXISTS storage_credits (
                storage TEXT NOT NULL, item TEXT NOT NULL, amount INTEGER NOT NULL CHECK (amount > 0),
                PRIMARY KEY(storage, item)
            );
            INSERT OR IGNORE INTO settings VALUES (1,'closed');
            CREATE TABLE IF NOT EXISTS ownership (id INTEGER PRIMARY KEY CHECK (id=1), account TEXT NOT NULL);
            CREATE TABLE IF NOT EXISTS members (
                nick TEXT COLLATE NOCASE PRIMARY KEY, digest TEXT UNIQUE NOT NULL, status TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS admissions (nick TEXT COLLATE NOCASE PRIMARY KEY);
            CREATE TABLE IF NOT EXISTS challenges (id TEXT PRIMARY KEY, nick TEXT NOT NULL, expiry INTEGER NOT NULL);
            CREATE TABLE IF NOT EXISTS sessions (
                digest TEXT PRIMARY KEY, nick TEXT NOT NULL REFERENCES members(nick), expiry INTEGER NOT NULL
            );
            CREATE TABLE IF NOT EXISTS projects (
                id TEXT PRIMARY KEY, name TEXT NOT NULL, owner TEXT NOT NULL REFERENCES members(nick),
                world TEXT NOT NULL, dimension TEXT NOT NULL, x INTEGER NOT NULL, y INTEGER NOT NULL, z INTEGER NOT NULL,
                total INTEGER NOT NULL, built INTEGER NOT NULL DEFAULT 0, revision INTEGER NOT NULL DEFAULT 0,
                schematic BLOB NOT NULL, digest TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS materials (
                project TEXT NOT NULL REFERENCES projects(id), item TEXT NOT NULL, name TEXT NOT NULL,
                required INTEGER NOT NULL, collected INTEGER NOT NULL DEFAULT 0, collector TEXT REFERENCES members(nick),
                PRIMARY KEY(project,item)
            );
            CREATE TABLE IF NOT EXISTS deliveries (
                project TEXT NOT NULL, item TEXT NOT NULL, nick TEXT NOT NULL REFERENCES members(nick),
                amount INTEGER NOT NULL, PRIMARY KEY(project,item,nick),
                FOREIGN KEY(project,item) REFERENCES materials(project,item)
            );
            CREATE TABLE IF NOT EXISTS points (
                id TEXT PRIMARY KEY, project TEXT NOT NULL REFERENCES projects(id), name TEXT NOT NULL,
                creator TEXT NOT NULL REFERENCES members(nick), dimension TEXT NOT NULL,
                x INTEGER NOT NULL, y INTEGER NOT NULL, z INTEGER NOT NULL
            );
            CREATE INDEX IF NOT EXISTS points_project ON points(project);
            CREATE TABLE IF NOT EXISTS audit (
                id INTEGER PRIMARY KEY, time TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP, actor TEXT NOT NULL,
                action TEXT NOT NULL, project TEXT, detail TEXT NOT NULL, request TEXT UNIQUE
            );
            CREATE INDEX IF NOT EXISTS audit_project_history ON audit(project,id);
            CREATE INDEX IF NOT EXISTS sessions_expiry ON sessions(expiry);
        """)
        db.execute("BEGIN IMMEDIATE")
        columns = {row[1] for row in db.execute("PRAGMA table_info(members)")}
        if "account" not in columns:
            db.execute("ALTER TABLE members ADD COLUMN account TEXT")
        db.execute("CREATE UNIQUE INDEX IF NOT EXISTS members_account ON members(account)")
        audit_columns = {row[1] for row in db.execute("PRAGMA table_info(audit)")}
        if "request_hash" not in audit_columns:
            db.execute("ALTER TABLE audit ADD COLUMN request_hash TEXT")
        project_columns = {row[1] for row in db.execute("PRAGMA table_info(projects)")}
        if "placement" not in project_columns:
            db.execute("ALTER TABLE projects ADD COLUMN placement TEXT")
        if "deleted_at" not in project_columns:
            db.execute("ALTER TABLE projects ADD COLUMN deleted_at TEXT")
        material_columns = {row[1] for row in db.execute("PRAGMA table_info(materials)")}
        if "goal" not in material_columns:
            db.execute("ALTER TABLE materials ADD COLUMN goal INTEGER NOT NULL DEFAULT 0")
            db.execute("ALTER TABLE materials ADD COLUMN baseline INTEGER NOT NULL DEFAULT 0")
            db.execute("""
                UPDATE materials SET goal=MAX(0,required-collected),
                    baseline=COALESCE((SELECT amount FROM deliveries
                        WHERE project=materials.project AND item=materials.item AND nick=materials.collector),0)
                WHERE collector IS NOT NULL
            """)
        db.commit()
    finally:
        db.close()


def text(data, key, limit):
    value = data.get(key)
    if not isinstance(value, str) or not value.strip() or len(value) > limit or not value.isprintable():
        raise Problem(400, "invalid_" + key)
    return value.strip()


def integer(data, key, low, high):
    value = data.get(key)
    if type(value) is not int or not low <= value <= high:
        raise Problem(400, "invalid_" + key)
    return value


def uuid_text(data, key):
    value = text(data, key, 36)
    try:
        return str(uuid.UUID(value))
    except ValueError:
        raise Problem(400, "invalid_" + key)


def audit(db, actor, action, detail, project=None, request=None):
    db.execute("INSERT INTO audit(actor,action,project,detail,request) VALUES (?,?,?,?,?)",
               (actor, action, project, json.dumps(detail, ensure_ascii=False), request))


def identity(db, token):
    if not TOKEN.fullmatch(token):
        raise Problem(401, "token_required")
    digest = hashlib.sha256(token.encode("ascii")).hexdigest()
    return db.execute("""
        SELECT m.* FROM sessions s JOIN members m ON m.nick=s.nick
        WHERE s.digest=? AND s.expiry>? AND m.account IS NOT NULL
    """, (digest, int(time.time()))).fetchone()


def owner_account(db):
    row = db.execute("SELECT account FROM ownership WHERE id=1").fetchone()
    return None if row is None else row["account"]


def set_owner(db, account):
    member = db.execute("SELECT nick,status FROM members WHERE account=?", (account,)).fetchone()
    if member is None or member["status"] != "active":
        raise Problem(409, "owner_account_not_active")
    if owner_account(db) != account:
        db.execute("INSERT INTO ownership VALUES (1,?) ON CONFLICT(id) DO UPDATE SET account=excluded.account",
                   (account,))
        audit(db, "console", "owner", {"nick": member["nick"], "account": account})
    return member["nick"]


def access_roster(db):
    rows = db.execute("""
        SELECT nick,status,COALESCE(account=(SELECT account FROM ownership WHERE id=1),0) AS owner FROM members
        UNION ALL SELECT nick,'invited',0 FROM admissions
        ORDER BY nick COLLATE NOCASE
    """)
    return [{"nick": row["nick"], "status": row["status"], "owner": bool(row["owner"])} for row in rows]


def moderate(db, action, data, actor):
    nick = text(data, "nick", 16)
    if not NICK.fullmatch(nick):
        raise Problem(400, "invalid_nick")
    member = db.execute("SELECT * FROM members WHERE nick=?", (nick,)).fetchone()
    if action == "allow":
        if member is not None:
            raise Problem(409, "member_exists")
        if db.execute("INSERT OR IGNORE INTO admissions VALUES (?)", (nick,)).rowcount:
            audit(db, actor, action, {"nick": nick})
        return "invited"
    if member is None:
        raise Problem(404, "member_missing")
    if action == "approve":
        if member["account"] is None or member["status"] != "pending":
            raise Problem(409, "request_not_pending")
        if data.get("code") is not None:
            code = text(data, "code", 12).lower()
            if not APPROVAL_CODE.fullmatch(code) or not secrets.compare_digest(member["digest"][:12], code):
                raise Problem(400, "invalid_code")
    if action == "unblock" and member["status"] != "blocked":
        raise Problem(409, "member_not_blocked")
    if action == "block" and member["account"] is not None and member["account"] == owner_account(db):
        raise Problem(409, "owner_protected")
    status = {"approve": "active", "block": "blocked", "unblock": "pending"}[action]
    if status != member["status"]:
        digest = secrets.token_hex(32) if action == "unblock" else member["digest"]
        db.execute("UPDATE members SET status=?,digest=? WHERE nick=?", (status, digest, member["nick"]))
        if status == "blocked":
            db.execute("DELETE FROM sessions WHERE nick=?", (member["nick"],))
            db.execute("UPDATE materials SET collector=NULL,goal=0,baseline=0 WHERE collector=?", (member["nick"],))
        audit(db, actor, action, {"nick": member["nick"]})
    return status


def verify_minecraft(nick, challenge):
    proof = hashlib.sha256(("litematica-plus-delta/v1:" + challenge).encode("ascii")).hexdigest()[:40]
    query = urllib.parse.urlencode({"username": nick, "serverId": proof})
    request = urllib.request.Request("https://sessionserver.mojang.com/session/minecraft/hasJoined?" + query)
    for attempt in range(2):
        try:
            with urllib.request.urlopen(request, timeout=5) as response:
                if response.status != 200:
                    raise Problem(401, "minecraft_auth")
                profile = json.loads(response.read(65536))
            reported_name = profile.get("name", nick)
            if not isinstance(reported_name, str) or reported_name.casefold() != nick.casefold():
                raise Problem(401, "minecraft_auth")
            return str(uuid.UUID(profile["id"]))
        except urllib.error.HTTPError as error:
            if error.code < 500 and error.code != 429:
                raise Problem(401, "minecraft_auth")
        except (OSError, ValueError, KeyError, TypeError, AttributeError):
            pass
        if attempt == 0:
            time.sleep(0.35)
    raise Problem(503, "minecraft_upstream")


def claim_challenge(path, pool, data):
    nick = text(data, "nick", 16)
    nonce = text(data, "challenge", 40)
    if not NICK.fullmatch(nick) or not CHALLENGE.fullmatch(nonce):
        raise Problem(401, "minecraft_auth")
    with database(path, True, pool) as db:
        record = db.execute("DELETE FROM challenges WHERE id=? AND nick=? COLLATE NOCASE AND expiry>? RETURNING id",
                            (nonce, nick, int(time.time()))).fetchone()
    if record is None:
        raise Problem(401, "minecraft_auth")
    return nick, verify_minecraft(nick, nonce)


def member_status(db, nick, account):
    member = db.execute("SELECT * FROM members WHERE account=?", (account,)).fetchone()
    if member is None:
        if db.execute("SELECT 1 FROM members WHERE nick=?", (nick,)).fetchone():
            raise Problem(404, "hidden")
        mode = db.execute("SELECT mode FROM settings WHERE id=1").fetchone()[0]
        invited = db.execute("SELECT 1 FROM admissions WHERE nick=?", (nick,)).fetchone()
        if mode == "closed" and invited is None:
            raise Problem(404, "hidden")
        status = "pending"
        digest = secrets.token_hex(32)
        db.execute("INSERT INTO members(nick,digest,status,account) VALUES (?,?,?,?)", (nick, digest, status, account))
        db.execute("DELETE FROM admissions WHERE nick=?", (nick,))
        audit(db, nick, "enroll", {"status": status, "account": account})
    else:
        nick, status, digest = member["nick"], member["status"], member["digest"]
    token = ""
    if status == "active":
        now = int(time.time())
        token = secrets.token_hex(32)
        db.execute("DELETE FROM sessions WHERE expiry<=?", (now,))
        db.execute("INSERT INTO sessions VALUES (?,?,?)",
                   (hashlib.sha256(token.encode("ascii")).hexdigest(), nick, now + 1800))
    return {"nick": nick, "status": status, "code": digest[:12] if status == "pending" else "", "token": token}


def project_state(db, project):
    materials = [dict(row) for row in db.execute("""
        SELECT m.item,m.name,m.required,m.collected,COALESCE(m.collector,'') AS collector,m.goal,
               MIN(m.goal,MAX(0,COALESCE(d.amount,0)-m.baseline)) AS completed
        FROM materials m LEFT JOIN deliveries d ON d.project=m.project AND d.item=m.item AND d.nick=m.collector
        WHERE m.project=? ORDER BY m.name,m.item
    """, (project,))]
    deliveries = [dict(row) for row in db.execute("""
        SELECT item,nick,amount FROM deliveries WHERE project=? ORDER BY nick,item
    """, (project,))]
    history = [dict(row) for row in db.execute("""
        SELECT time,actor,CASE WHEN action='deliver_storage' THEN 'deliver' ELSE action END AS action,detail
        FROM audit WHERE project=? ORDER BY id DESC LIMIT 30
    """, (project,))]
    points = [dict(row) for row in db.execute("""
        SELECT id,name,creator,dimension,x,y,z FROM points WHERE project=? ORDER BY name COLLATE NOCASE,id
    """, (project,))]
    return {"materials": materials, "deliveries": deliveries, "history": history, "points": points}


def publish(db, data, nick, request):
    name = text(data, "name", 100)
    world = text(data, "world", 320)
    dimension = text(data, "dimension", 128)
    coords = [integer(data, key, -30000000, 30000000) for key in ("x", "y", "z")]
    total = integer(data, "total", 1, 10000000000)
    encoded = text(data, "schematic", MAX_SCHEMATIC * 4 // 3 + 4)
    try:
        schematic = base64.b64decode(encoded, validate=True)
    except ValueError:
        raise Problem(400, "invalid_schematic")
    if len(schematic) > MAX_SCHEMATIC or not schematic.startswith(b"\x1f\x8b"):
        raise Problem(400, "invalid_schematic")
    materials = data.get("materials")
    if not isinstance(materials, list) or not 1 <= len(materials) <= 10000:
        raise Problem(400, "invalid_materials")
    project = str(uuid.uuid4())
    rows = {}
    for row in materials:
        if not isinstance(row, dict):
            raise Problem(400, "invalid_materials")
        item = text(row, "item", 160)
        if not IDENTIFIER.fullmatch(item) or item in rows:
            raise Problem(400, "invalid_item")
        rows[item] = (project, item, text(row, "name", 160), integer(row, "required", 1, 10000000000))
    digest = hashlib.sha256(schematic).hexdigest()
    db.execute("""
        INSERT INTO projects(id,name,owner,world,dimension,x,y,z,total,schematic,digest)
        VALUES (?,?,?,?,?,?,?,?,?,?,?)
    """, (project, name, nick, world, dimension, *coords, total, schematic, digest))
    db.executemany("INSERT INTO materials(project,item,name,required) VALUES (?,?,?,?)", rows.values())
    audit(db, nick, "publish", {"name": name, "x": coords[0], "y": coords[1], "z": coords[2]}, project, request)
    return {"id": project}


def correct_delivery(db, data, project, item, material, actor, owner, request):
    target = text(data, "nick", 16)
    if not owner and target.casefold() != actor.casefold():
        raise Problem(403, "delivery_forbidden")
    row = db.execute("""
        SELECT deliveries.nick,deliveries.amount FROM deliveries JOIN members ON members.nick=deliveries.nick
        WHERE project=? AND item=? AND members.nick=?
    """, (project, item, target)).fetchone()
    if row is None:
        raise Problem(409, "delivery_missing")
    amount = integer(data, "amount", 1, min(row["amount"], material["collected"]))
    args = (project, item, row["nick"])
    if amount == row["amount"]:
        db.execute("DELETE FROM deliveries WHERE project=? AND item=? AND nick=?", args)
    else:
        db.execute("UPDATE deliveries SET amount=amount-? WHERE project=? AND item=? AND nick=?", (amount, *args))
    db.execute("UPDATE materials SET collected=collected-? WHERE project=? AND item=?", (amount, project, item))
    audit(db, actor, "correct_delivery", {"item": item, "nick": row["nick"], "amount": amount}, project, request)


def assign(db, data, project, row, nick, owner):
    target = data.get("collector")
    if not isinstance(target, str):
        raise Problem(400, "invalid_collector")
    if target:
        active = db.execute("SELECT nick FROM members WHERE nick=? AND status='active'", (target,)).fetchone()
        if active is None:
            raise Problem(400, "invalid_collector")
        target = active[0]
    current = row["collector"] or ""
    expected = data.get("expected")
    if expected is not None and expected != current:
        raise Problem(409, "assignment_changed")
    if not owner and (current not in ("", nick) or not current and target not in ("", nick)):
        raise Problem(403, "assignment_forbidden")
    item = row["item"]
    if target:
        left = max(0, row["required"] - row["collected"])
        goal = data.get("goal", left)
        if type(goal) is not int or not 1 <= goal <= left:
            raise Problem(400, "invalid_goal")
        progress = db.execute("SELECT amount FROM deliveries WHERE project=? AND item=? AND nick=?",
                              (project, item, target)).fetchone()
        baseline = progress[0] if progress else 0
    else:
        goal = baseline = 0
    db.execute("UPDATE materials SET collector=?,goal=?,baseline=? WHERE project=? AND item=?",
               (target or None, goal, baseline, project, item))
    return {"item": item, "collector": target, "goal": goal}


def change_point(db, action, data, project, world, nick, owner, request):
    if action == "point_add":
        if text(data, "world", 240) != world:
            raise Problem(409, "wrong_world")
        name = text(data, "name", 64)
        dimension = text(data, "dimension", 100)
        if not re.fullmatch(r"[a-z0-9_.-]+:[a-z0-9/_.-]+", dimension):
            raise Problem(400, "invalid_dimension")
        if db.execute("SELECT COUNT(*) FROM points WHERE project=?", (project,)).fetchone()[0] >= 128:
            raise Problem(409, "point_limit")
        x = integer(data, "x", -30000000, 30000000)
        y = integer(data, "y", -2048, 2048)
        z = integer(data, "z", -30000000, 30000000)
        db.execute("INSERT INTO points VALUES (?,?,?,?,?,?,?,?)", (request, project, name, nick, dimension, x, y, z))
    else:
        point = uuid_text(data, "point")
        row = db.execute("SELECT name,creator FROM points WHERE project=? AND id=?", (project, point)).fetchone()
        if row is None:
            raise Problem(404, "point_missing")
        if not owner and row["creator"] != nick:
            raise Problem(403, "point_forbidden")
        name = row["name"]
        db.execute("DELETE FROM points WHERE project=? AND id=?", (project, point))
    audit(db, nick, action, {"name": name}, project, request)


def project_placement(project):
    if project["placement"] is not None:
        return json.loads(project["placement"])
    return {"x": project["x"], "y": project["y"], "z": project["z"], "rotation": "", "mirror": ""}


def edit_project(db, data, project, meta, nick, owner, request):
    if not owner and meta["owner"] != nick:
        raise Problem(403, "project_edit_forbidden")
    if integer(data, "revision", 0, 10000000000) != meta["revision"]:
        raise Problem(409, "refresh_progress")
    name = text(data, "name", 100)
    placement = {key: integer(data, key, -30000000, 30000000) for key in ("x", "y", "z")}
    rotation = data.get("rotation")
    mirror = data.get("mirror")
    if rotation not in ("", "NONE", "CLOCKWISE_90", "CLOCKWISE_180", "COUNTERCLOCKWISE_90"):
        raise Problem(400, "invalid_rotation")
    if mirror not in ("", "NONE", "LEFT_RIGHT", "FRONT_BACK"):
        raise Problem(400, "invalid_mirror")
    placement.update(rotation=rotation, mirror=mirror)
    moved = project_placement(meta) != placement
    db.execute("""
        UPDATE projects SET name=?,placement=?,built=?,revision=revision+1 WHERE id=?
    """, (name, json.dumps(placement) if moved else meta["placement"], 0 if moved else meta["built"], project))
    audit(db, nick, "project_edit", {"name": name, **placement, "moved": moved}, project, request)


def dispatch(db, action, data, token):
    if action == "begin":
        nick = text(data, "nick", 16)
        if not NICK.fullmatch(nick):
            raise Problem(400, "invalid_nick")
        now = int(time.time())
        db.execute("DELETE FROM challenges WHERE expiry<=?", (now,))
        if db.execute("SELECT COUNT(*) FROM challenges").fetchone()[0] >= 512:
            raise Problem(503, "storage_unavailable")
        nonce = secrets.token_hex(20)
        db.execute("INSERT INTO challenges VALUES (?,?,?)", (nonce, nick, now + 90))
        return {"challenge": nonce}
    if not TOKEN.fullmatch(token):
        raise Problem(404, "hidden")
    member = identity(db, token)
    if member is None or member["status"] != "active":
        raise Problem(404, "hidden")
    nick = member["nick"]
    owner = member["account"] == owner_account(db)
    if action in ADMIN_ACTIONS:
        if not owner:
            raise Problem(404, "owner_required")
        if action == "admin_list":
            return {"entries": access_roster(db)}
        return {"status": moderate(db, action.removeprefix("admin_"), data, nick)}
    if action == "list":
        result = [dict(row) for row in db.execute("""
            SELECT p.id,p.name,p.owner,p.world,p.dimension,p.x,p.y,p.z,p.total,p.built,p.revision,p.digest,p.placement,
                   SUM(m.required) AS required,SUM(m.collected) AS collected
            FROM projects p JOIN materials m ON m.project=p.id WHERE p.deleted_at IS NULL
            GROUP BY p.id ORDER BY p.rowid DESC
        """)]
        for project in result:
            if project["placement"] is not None:
                project["placement"] = project_placement(project)
        names = [row[0] for row in db.execute("SELECT nick FROM members WHERE status='active' ORDER BY nick")]
        return {"projects": result, "members": names, "owner": owner}
    project = None if action == "publish" else uuid_text(data, "id")
    if action not in PROJECT_MUTATIONS:
        return project_action(db, action, data, project, nick, owner)
    request = uuid_text(data, "request")
    payload = {key: value for key, value in data.items() if key not in ("id", "request")}
    fingerprint = hashlib.sha256(json.dumps(payload, sort_keys=True, separators=(",", ":")).encode("ascii")).hexdigest()
    prior = db.execute("SELECT actor,action,project,request_hash FROM audit WHERE request=?", (request,)).fetchone()
    if prior:
        if (prior["actor"] != nick or prior["action"] != action
                or project is not None and prior["project"] != project
                or prior["request_hash"] is not None and prior["request_hash"] != fingerprint):
            raise Problem(409, "request_conflict")
        return {"id": prior["project"]}
    result = (publish(db, data, nick, request) if action == "publish"
              else project_action(db, action, data, project, nick, owner, request))
    db.execute("UPDATE audit SET request_hash=? WHERE request=?", (fingerprint, request))
    return result


def project_action(db, action, data, project, nick, owner, request=None):
    meta = db.execute("""
        SELECT name,total,revision,world,owner,built,x,y,z,placement
        FROM projects WHERE id=? AND deleted_at IS NULL
    """, (project,)).fetchone()
    if meta is None:
        raise Problem(404, "project_missing")
    if action == "details":
        return project_state(db, project)
    if action == "storage_details":
        storage = storage_key(data)
        result = project_state(db, project)
        result["credited"] = dict(db.execute("SELECT item,amount FROM storage_credits WHERE storage=?", (storage,)))
        return result
    if action == "download":
        return db.execute("SELECT schematic FROM projects WHERE id=?", (project,)).fetchone()[0]
    if action == "project_delete":
        if not owner and meta["owner"] != nick:
            raise Problem(403, "project_delete_forbidden")
        db.execute("UPDATE projects SET deleted_at=CURRENT_TIMESTAMP WHERE id=?", (project,))
        audit(db, nick, action, {"name": meta["name"]}, project, request)
        return {"id": project}
    if action == "project_edit":
        edit_project(db, data, project, meta, nick, owner, request)
        return {"id": project}
    if action == "build":
        if meta["placement"] is not None and data.get("placement") != project_placement(meta):
            raise Problem(409, "refresh_progress")
        revision = integer(data, "revision", 0, 10000000000)
        if revision != meta["revision"]:
            raise Problem(409, "refresh_progress")
        built = integer(data, "built", 0, meta["total"])
        db.execute("UPDATE projects SET built=?,revision=revision+1 WHERE id=?", (built, project))
        audit(db, nick, action, {"built": built, "total": meta["total"]}, project, request)
        return {"id": project}
    if action in ("point_add", "point_remove"):
        change_point(db, action, data, project, meta["world"], nick, owner, request)
        return {"id": project}
    if action not in ("assign", "deliver", "deliver_storage", "correct_delivery"):
        raise Problem(404, "unknown_action")
    item = text(data, "item", 160)
    row = db.execute("SELECT * FROM materials WHERE project=? AND item=?", (project, item)).fetchone()
    if row is None:
        raise Problem(404, "item_missing")
    if action == "correct_delivery":
        correct_delivery(db, data, project, item, row, nick, owner, request)
        return {"id": project}
    detail = {"item": item}
    if action == "assign":
        detail = assign(db, data, project, row, nick, owner)
    else:
        left = row["required"] - row["collected"]
        amount = integer(data, "amount", 1, left)
        if action == "deliver_storage":
            storage = storage_key(data)
            stock = integer(data, "stock", 1, 10000000000)
            db.execute("""
                INSERT INTO storage_credits(storage,item,amount)
                SELECT ?,?,? WHERE ?<=?
                ON CONFLICT(storage,item) DO UPDATE SET amount=storage_credits.amount+excluded.amount
                WHERE storage_credits.amount+excluded.amount<=?
            """, (storage, item, amount, amount, stock, stock))
            if db.execute("SELECT changes()").fetchone()[0] != 1:
                raise Problem(409, "storage_already_credited")
            detail["storage"] = storage
        db.execute("UPDATE materials SET collected=collected+? WHERE project=? AND item=?", (amount, project, item))
        db.execute("""
            INSERT INTO deliveries VALUES (?,?,?,?) ON CONFLICT(project,item,nick) DO UPDATE SET amount=amount+excluded.amount
        """, (project, item, nick, amount))
        detail["amount"] = amount
    audit(db, nick, action, detail, project, request)
    return {"id": project}


def storage_key(data):
    value = text(data, "storage", 64)
    if not TOKEN.fullmatch(value):
        raise Problem(400, "invalid_storage")
    return value


class DeltaServer(ThreadingHTTPServer):
    request_queue_size = 32

    def __init__(self, address, handler):
        self.slots = BoundedSemaphore(MAX_CONNECTIONS)
        super().__init__(address, handler)

    def process_request(self, request, client_address):
        if not self.slots.acquire(blocking=False):
            self.shutdown_request(request)
            return
        try:
            super().process_request(request, client_address)
        except BaseException:
            self.slots.release()
            raise

    def process_request_thread(self, request, client_address):
        try:
            super().process_request_thread(request, client_address)
        finally:
            self.slots.release()


class Handler(BaseHTTPRequestHandler):
    def setup(self):
        self.request.settimeout(20)
        super().setup()

    def answer(self, status, result):
        binary = isinstance(result, bytes)
        output = result if binary else json.dumps(result, ensure_ascii=False).encode("utf-8")
        try:
            self.send_response(status)
            self.send_header("Content-Type", "application/octet-stream" if binary else "application/json; charset=utf-8")
            self.send_header("Cache-Control", "no-store")
            self.send_header("Content-Length", str(len(output)))
            self.end_headers()
            self.wfile.write(output)
        except (BrokenPipeError, ConnectionResetError, TimeoutError):
            self.close_connection = True

    def do_POST(self):
        action = self.path.removeprefix("/v1/")
        if self.path != "/v1/" + action or action not in ACTIONS:
            self.answer(404, {"error": "unknown_action"})
            return
        try:
            authorization = self.headers.get("Authorization", "")
            prefix = "Bearer "
            token = authorization[len(prefix):] if authorization.startswith(prefix) else ""
            if action not in ("begin", "join") and not TOKEN.fullmatch(token):
                raise Problem(404, "hidden")
            size = int(self.headers.get("Content-Length", "0"))
            limit = MAX_BODY if action == "publish" else MAX_CONTROL_BODY
            if not 1 <= size <= limit:
                raise Problem(413, "invalid_size")
            raw = self.rfile.read(size)
            if len(raw) != size:
                raise Problem(400, "invalid_body")
            data = json.loads(raw)
            if not isinstance(data, dict):
                raise Problem(400, "invalid_body")
            if action == "join":
                nick, account = claim_challenge(self.server.db_path, self.server.pool, data)
                with database(self.server.db_path, True, self.server.pool) as db:
                    result = member_status(db, nick, account)
            else:
                with database(self.server.db_path, action not in READ_ACTIONS, self.server.pool) as db:
                    result = dispatch(db, action, data, token)
            self.answer(200, result)
        except Problem as error:
            self.answer(error.status, {"error": error.code})
        except (ValueError, RecursionError):
            self.answer(400, {"error": "invalid_body"})
        except sqlite3.Error as error:
            self.log_error("%s", error)
            self.answer(503, {"error": "storage_unavailable"})
        except (BrokenPipeError, ConnectionResetError, TimeoutError):
            self.close_connection = True

    def do_GET(self):
        self.send_error(404)

    def do_HEAD(self):
        self.send_error(404)


def console(args):
    with database(args.db, args.action not in ("members", "audit")) as db:
        if args.action == "mode":
            db.execute("UPDATE settings SET mode=? WHERE id=1", (args.mode,))
            audit(db, "console", "mode", {"mode": args.mode})
        elif args.action == "members":
            for row in db.execute("SELECT nick,status,account FROM members ORDER BY nick"):
                print(row["nick"], row["status"], row["account"] or "legacy")
            for row in db.execute("SELECT nick FROM admissions ORDER BY nick"):
                print(row["nick"], "invited")
        elif args.action == "audit":
            for row in db.execute("SELECT * FROM audit ORDER BY id DESC LIMIT ?", (args.limit,)):
                print(json.dumps(dict(row), ensure_ascii=False))
        elif args.action == "owner":
            account = uuid_text({"account": args.account}, "account")
            print(set_owner(db, account), "owner", account)
        else:
            status = moderate(db, args.action, vars(args), "console")
            print(args.nick, status)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--db", type=Path, default=Path("delta.sqlite3"))
    commands = parser.add_subparsers(dest="action", required=True)
    serve = commands.add_parser("serve")
    serve.add_argument("--port", type=int, default=8765)
    commands.add_parser("mode").add_argument("mode", choices=("open", "closed"))
    commands.add_parser("members")
    commands.add_parser("owner").add_argument("account")
    commands.add_parser("audit").add_argument("--limit", type=int, default=50)
    for name in MODERATION:
        command = commands.add_parser(name)
        command.add_argument("nick")
        if name == "approve":
            command.add_argument("code", nargs="?")
    args = parser.parse_args()
    bootstrap(args.db)
    if args.action == "serve":
        server = DeltaServer(("127.0.0.1", args.port), Handler)
        server.daemon_threads = False
        server.db_path = args.db
        server.pool = LifoQueue()
        connections = [connect(args.db) for _ in range(8)]
        for connection in connections:
            server.pool.put(connection)
        try:
            with server:
                server.serve_forever()
        finally:
            for connection in connections:
                connection.close()
    else:
        try:
            console(args)
        except Problem as error:
            raise SystemExit(error.code)


if __name__ == "__main__":
    main()
