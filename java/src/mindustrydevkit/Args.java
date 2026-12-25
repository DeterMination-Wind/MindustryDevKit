package mindustrydevkit;

import java.util.LinkedHashMap;
import java.util.Map;

/** Minimal `--key value` / `--flag` argument parser. */
public final class Args{
    private final Map<String, String> values = new LinkedHashMap<>();

    public Args(String[] argv){
        for(int i = 0; i < argv.length; i++){
            String a = argv[i];
            if(!a.startsWith("--")) continue;
            String key = a.substring(2);
            if(key.contains("=")){
                int eq = key.indexOf('=');
                values.put(key.substring(0, eq), key.substring(eq + 1));
            }else if(i + 1 < argv.length && !argv[i + 1].startsWith("--")){
                values.put(key, argv[++i]);
            }else{
                values.put(key, "true");
            }
        }
    }

    public boolean has(String key){ return values.containsKey(key); }
    public String str(String key, String def){ return values.getOrDefault(key, def); }
    public String require(String key){ String v = values.get(key); if(v == null) throw new IllegalArgumentException("missing --" + key); return v; }
    public int intArg(String key, int def){ return has(key) ? Integer.parseInt(values.get(key)) : def; }
    public long longArg(String key, long def){ return has(key) ? Long.parseLong(values.get(key)) : def; }
    public double doubleArg(String key, double def){ return has(key) ? Double.parseDouble(values.get(key)) : def; }
    public float floatArg(String key, float def){ return has(key) ? Float.parseFloat(values.get(key)) : def; }
}
