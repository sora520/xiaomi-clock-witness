package com.clockwitness.hook;

/** 手写的最小 JSON 序列化，避免引入依赖。 */
final class Json {

    private Json() {
    }

    static String str(String s) {
        if (s == null) {
            return "null";
        }
        StringBuilder b = new StringBuilder(s.length() + 8);
        b.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"':
                    b.append("\\\"");
                    break;
                case '\\':
                    b.append("\\\\");
                    break;
                case '\n':
                    b.append("\\n");
                    break;
                case '\r':
                    b.append("\\r");
                    break;
                case '\t':
                    b.append("\\t");
                    break;
                default:
                    if (c < 0x20) {
                        b.append(String.format("\\u%04x", (int) c));
                    } else {
                        b.append(c);
                    }
            }
        }
        b.append('"');
        return b.toString();
    }

    static String alarm(AlarmInfo a) {
        if (a == null) {
            return "null";
        }
        return "{\"id\":" + a.id
                + ",\"time\":" + a.time
                + ",\"hour\":" + a.hour
                + ",\"minutes\":" + a.minutes
                + ",\"label\":" + str(a.label)
                + ",\"vibrate\":" + a.vibrate
                + ",\"silent\":" + a.silent
                + ",\"type\":" + a.type
                + ",\"uri\":" + str(a.alertUri)
                + "}";
    }
}
