import base64
import gzip
import tempfile
import unittest
import uuid
from pathlib import Path

import server


class AccessTest(unittest.TestCase):
    def setUp(self):
        self.folder = tempfile.TemporaryDirectory()
        self.addCleanup(self.folder.cleanup)
        self.path = Path(self.folder.name) / "delta.sqlite3"
        server.bootstrap(self.path)
        self.owner, self.member, self.applicant = (str(uuid.uuid4()) for _ in range(3))
        for nick, account in (("OwnerMC", self.owner), ("MemberMC", self.member)):
            with server.database(self.path, True) as db:
                server.moderate(db, "allow", {"nick": nick}, "console")
                request = server.member_status(db, nick, account)
                server.moderate(db, "approve", {"nick": nick, "code": request["code"]}, "console")
        with server.database(self.path, True) as db:
            server.set_owner(db, self.owner)
        self.owner_token = self.join("OwnerMC", self.owner)["token"]
        self.member_token = self.join("MemberMC", self.member)["token"]

    def call(self, action, token, **values):
        with server.database(self.path, True) as db:
            return server.dispatch(db, action, values, token)

    def join(self, nick, account):
        with server.database(self.path, True) as db:
            return server.member_status(db, nick, account)

    def rejected(self, status, error_code, action, token, **values):
        with self.assertRaises(server.Problem) as context:
            self.call(action, token, **values)
        self.assertEqual((status, error_code), (context.exception.status, context.exception.code))

    def test_owner_can_moderate_and_blocking_revokes_an_existing_session(self):
        self.assertTrue(self.call("list", self.owner_token)["owner"])
        self.assertFalse(self.call("list", self.member_token)["owner"])
        for action in server.ADMIN_ACTIONS:
            self.rejected(404, "owner_required", action, self.member_token, nick="NewMember", code="123456789abc")
        self.rejected(404, "hidden", "admin_list", "")
        self.assertEqual("invited", self.call("admin_allow", self.owner_token, nick="NewMember")["status"])
        pending = self.join("NewMember", self.applicant)
        roster = self.call("admin_list", self.owner_token)["entries"]
        self.assertIn({"nick": "NewMember", "status": "pending", "owner": False}, roster)
        wrong_code = "000000000000" if pending["code"] != "000000000000" else "111111111111"
        self.rejected(400, "invalid_code", "admin_approve", self.owner_token, nick="NewMember", code=wrong_code)
        self.call("admin_approve", self.owner_token, nick="newmember", code=pending["code"])
        token = self.join("NewMember", self.applicant)["token"]
        self.assertTrue(token)
        self.rejected(409, "owner_protected", "admin_block", self.owner_token, nick="ownermc")
        self.call("admin_block", self.owner_token, nick="NewMember")
        self.rejected(404, "hidden", "list", token)
        self.assertEqual("blocked", self.join("NewMember", self.applicant)["status"])
        self.call("admin_unblock", self.owner_token, nick="NewMember")
        self.assertEqual("pending", self.join("NewMember", self.applicant)["status"])
        self.rejected(404, "hidden", "list", token)

    def test_owner_transfer_takes_effect_for_existing_sessions(self):
        with server.database(self.path, True) as db:
            server.set_owner(db, self.member)
        self.rejected(404, "owner_required", "admin_list", self.owner_token)
        self.assertFalse(self.call("list", self.owner_token)["owner"])
        self.assertTrue(self.call("list", self.member_token)["owner"])
        self.assertIn({"nick": "MemberMC", "status": "active", "owner": True},
                      self.call("admin_list", self.member_token)["entries"])

    def test_corrections_keep_participant_totals_and_project_progress_consistent(self):
        item = "minecraft:stone"
        project = self.call("publish", self.owner_token, request=str(uuid.uuid4()), name="Build", world="test",
                            dimension="minecraft:overworld", x=0, y=64, z=0, total=10,
                            schematic=base64.b64encode(gzip.compress(b"fixture")).decode("ascii"),
                            materials=[{"item": item, "name": "Stone", "required": 10}])["id"]
        for token, amount in ((self.owner_token, 2), (self.member_token, 5)):
            self.call("deliver", token, id=project, item=item, amount=amount, request=str(uuid.uuid4()))
        self.rejected(403, "delivery_forbidden", "correct_delivery", self.member_token,
                      id=project, item=item, nick="OwnerMC", amount=1, request=str(uuid.uuid4()))
        self.rejected(400, "invalid_amount", "correct_delivery", self.member_token,
                      id=project, item=item, nick="MemberMC", amount=6, request=str(uuid.uuid4()))
        change = dict(id=project, item=item, nick="membermc", amount=2, request=str(uuid.uuid4()))
        self.call("correct_delivery", self.member_token, **change)
        self.call("correct_delivery", self.member_token, **change)
        after_partial = self.call("details", self.owner_token, id=project)
        self.assertEqual(5, after_partial["materials"][0]["collected"])
        self.assertIn(dict(item=item, nick="MemberMC", amount=3), after_partial["deliveries"])
        self.call("correct_delivery", self.owner_token, id=project, item=item, nick="MemberMC", amount=3,
                  request=str(uuid.uuid4()))
        final = self.call("details", self.owner_token, id=project)
        self.assertEqual([dict(item=item, nick="OwnerMC", amount=2)], final["deliveries"])
        self.assertEqual(2, self.call("list", self.member_token)["projects"][0]["collected"])
        adjustments = [entry for entry in final["history"] if entry["action"] == "correct_delivery"]
        self.assertEqual(["OwnerMC", "MemberMC"], [entry["actor"] for entry in adjustments])

    def test_storage_stock_is_shared_across_projects_and_members(self):
        item = "minecraft:stone"
        storage = "a" * 64

        def publish(name):
            return self.call("publish", self.owner_token, request=str(uuid.uuid4()), name=name, world="test",
                             dimension="minecraft:overworld", x=0, y=64, z=0, total=20,
                             schematic=base64.b64encode(gzip.compress(b"fixture")).decode("ascii"),
                             materials=[{"item": item, "name": "Stone", "required": 20}])["id"]

        first, second = publish("First"), publish("Second")
        original = dict(id=first, item=item, amount=3, stock=5, storage=storage, request=str(uuid.uuid4()))
        self.call("deliver_storage", self.owner_token, **original)
        self.call("deliver_storage", self.owner_token, **original)
        self.rejected(409, "storage_already_credited", "deliver_storage", self.member_token,
                      id=second, item=item, amount=3, stock=5, storage=storage, request=str(uuid.uuid4()))
        self.call("deliver_storage", self.member_token, id=second, item=item, amount=2, stock=5,
                  storage=storage, request=str(uuid.uuid4()))
        server.bootstrap(self.path)
        for token in (self.owner_token, self.member_token):
            for project in (first, second):
                self.rejected(409, "storage_already_credited", "deliver_storage", token,
                              id=project, item=item, amount=1, stock=5, storage=storage, request=str(uuid.uuid4()))
        self.call("deliver_storage", self.member_token, id=second, item=item, amount=2, stock=7,
                  storage=storage, request=str(uuid.uuid4()))
        other_storage = "b" * 64
        self.call("deliver_storage", self.owner_token, id=first, item=item, amount=1, stock=1,
                  storage=other_storage, request=str(uuid.uuid4()))
        first_details = self.call("storage_details", self.owner_token, id=first, storage=storage)
        second_details = self.call("storage_details", self.member_token, id=second, storage=storage)
        self.assertEqual(({item: 7}, 4), (first_details["credited"], first_details["materials"][0]["collected"]))
        self.assertEqual(({item: 7}, 4), (second_details["credited"], second_details["materials"][0]["collected"]))


if __name__ == "__main__":
    unittest.main()
