package com.ledger.service;

import java.util.*;

/**
 * 明细类型分类清单。
 * 清单中的重复项统一去重；数据库里未列出的明细类型保留原文并标记未分类。
 */
public final class FlowTypeCatalog {
    public static final Map<String, List<String>> CURATED;

    static {
        Map<String, List<String>> m = new LinkedHashMap<>();
        m.put("扣款", unique(
                "售后费用-延迟发货",
                "售后费用-售后补偿消费者",
                "售后费用-运费补偿",
                "售后费用-缺货",
                "售后费用-虚假发货"
        ));
        m.put("其他", unique(
                "其他收入-申诉补回",
                "技术服务费-技术服务费",
                "售后费用-欺诈发货"
        ));
        CURATED = Collections.unmodifiableMap(m);
    }

    private FlowTypeCatalog() {
    }

    private static List<String> unique(String... values) {
        return List.copyOf(new LinkedHashSet<>(Arrays.asList(values)));
    }

    public static String detailType(String type, String desc) {
        if (desc == null || desc.isBlank()) {
            return type == null || type.isBlank() ? "未分类" : "未分类（" + type + "）";
        }
        return desc.trim();
    }

    public static boolean classified(String type, String desc) {
        List<String> list = CURATED.get(type);
        // 不在本次校验清单内的类型（交易收入、退款等）不标记为未分类。
        if (list == null) return true;
        return desc != null && list.contains(desc.trim());
    }

    public static Map<String, Object> audit(List<Map<String, Object>> rows) {
        Map<String, Set<String>> found = new LinkedHashMap<>();
        Map<String, List<String>> missing = new LinkedHashMap<>();
        List<Map<String, Object>> unclassified = new ArrayList<>();

        for (String type : CURATED.keySet()) {
            found.put(type, new LinkedHashSet<>());
        }
        for (Map<String, Object> r : rows) {
            String type = String.valueOf(r.get("bizType"));
            String desc = r.get("bizDesc") == null ? "" : String.valueOf(r.get("bizDesc")).trim();
            if (!CURATED.containsKey(type)) continue;
            if (CURATED.get(type).contains(desc)) {
                found.get(type).add(desc);
            } else {
                Map<String, Object> u = new LinkedHashMap<>();
                u.put("type", type);
                u.put("detailType", detailType(type, desc));
                u.put("count", r.get("cnt"));
                unclassified.add(u);
            }
        }
        int missingCount = 0;
        for (Map.Entry<String, List<String>> e : CURATED.entrySet()) {
            List<String> miss = new ArrayList<>();
            for (String v : e.getValue()) {
                if (!found.get(e.getKey()).contains(v)) miss.add(v);
            }
            missing.put(e.getKey(), miss);
            missingCount += miss.size();
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("curated", CURATED);
        out.put("found", found);
        out.put("missing", missing);
        out.put("missingCount", missingCount);
        out.put("unclassified", unclassified);
        out.put("ok", missingCount == 0);
        return out;
    }
}
