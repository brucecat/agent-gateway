package io.agentgateway.controlplane.support;

import java.util.regex.Pattern;

public final class Names {

    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,99}");
    private static final Pattern MODEL_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:/-]{0,99}");

    private Names() {
    }

    public static void requireIdentifier(String field, String value) {
        if (value == null || !IDENTIFIER.matcher(value).matches()) {
            throw ControlPlaneException.badRequest("INVALID_NAME",
                    field + " must match [A-Za-z0-9][A-Za-z0-9._-]{0,99}");
        }
    }

    public static void requireModelName(String value) {
        if (value == null || !MODEL_NAME.matcher(value).matches()) {
            throw ControlPlaneException.badRequest("INVALID_NAME",
                    "model_name must match [A-Za-z0-9][A-Za-z0-9._:/-]{0,99}");
        }
    }
}
