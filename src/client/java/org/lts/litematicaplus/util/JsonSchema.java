package org.lts.litematicaplus.util;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.math.BigDecimal;

public final class JsonSchema {
    private JsonSchema() {
    }

    /** Check the envelope before Gson can reject changed field types or narrow a version to int. */
    public static boolean newer(JsonObject root, String field, int supported) {
        JsonElement version = root.get(field);
        return version != null && version.isJsonPrimitive()
                && version.getAsBigDecimal().compareTo(BigDecimal.valueOf(supported)) > 0;
    }
}
