package mindustrydevkit;

import java.util.List;
import java.util.Map;

/** Tiny dependency-free deterministic JSON serializer (maps, lists, strings, numbers, booleans, null). */
public final class Json{
    private Json(){}

    public static String pretty(Object value){
        StringBuilder sb = new StringBuilder();
        write(sb, value, 0, true);
        sb.append('\n');
        return sb.toString();
    }

    public static String compact(Object value){
        StringBuilder sb = new StringBuilder();
        write(sb, value, 0, false);
        return sb.toString();
    }

    private static void write(StringBuilder sb, Object v, int indent, boolean pretty){
        if(v == null){
            sb.append("null");
        }else if(v instanceof String s){
            quote(sb, s);
        }else if(v instanceof Boolean b){
            sb.append(b ? "true" : "false");
        }else if(v instanceof Number n){
            if(n instanceof Double d && (d.isNaN() || d.isInfinite())){
                quote(sb, String.valueOf(d));
            }else if(n instanceof Float f && (f.isNaN() || f.isInfinite())){
                quote(sb, String.valueOf(f));
            }else{
                sb.append(n);
            }
        }else if(v instanceof Map<?, ?> m){
            if(m.isEmpty()){ sb.append("{}"); return; }
            sb.append('{');
            boolean first = true;
            for(Map.Entry<?, ?> e : m.entrySet()){
                if(!first) sb.append(',');
                first = false;
                if(pretty) newline(sb, indent + 1);
                quote(sb, String.valueOf(e.getKey()));
                sb.append(pretty ? ": " : ":");
                write(sb, e.getValue(), indent + 1, pretty);
            }
            if(pretty) newline(sb, indent);
            sb.append('}');
        }else if(v instanceof List<?> l){
            if(l.isEmpty()){ sb.append("[]"); return; }
            sb.append('[');
            boolean first = true;
            for(Object o : l){
                if(!first) sb.append(',');
                first = false;
                if(pretty) newline(sb, indent + 1);
                write(sb, o, indent + 1, pretty);
            }
            if(pretty) newline(sb, indent);
            sb.append(']');
        }else if(v.getClass().isArray()){
            sb.append('[');
            int len = java.lang.reflect.Array.getLength(v);
            for(int i = 0; i < len; i++){
                if(i > 0) sb.append(',');
                write(sb, java.lang.reflect.Array.get(v, i), indent + 1, pretty);
            }
            sb.append(']');
        }else{
            quote(sb, String.valueOf(v));
        }
    }

    private static void newline(StringBuilder sb, int indent){
        sb.append('\n');
        for(int i = 0; i < indent; i++) sb.append("  ");
    }

    private static void quote(StringBuilder sb, String s){
        sb.append('"');
        for(int i = 0; i < s.length(); i++){
            char c = s.charAt(i);
            switch(c){
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                default -> {
                    if(c < 0x20) sb.append(String.format("\\u%04x", (int)c));
                    else sb.append(c);
                }
            }
        }
        sb.append('"');
    }
}
