package com.smarttijara.auth;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Service
public class SellerService {

    private static final int MAX_PERMITTED_DISCOUNT_PERCENT = 20;
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final SellerRepository sellerRepository;
    private final ObjectMapper objectMapper;

    public SellerService(SellerRepository sellerRepository) {
        this(sellerRepository, new ObjectMapper());
    }

    @Autowired
    public SellerService(SellerRepository sellerRepository, ObjectMapper objectMapper) {
        this.sellerRepository = sellerRepository;
        this.objectMapper = objectMapper != null ? objectMapper : new ObjectMapper();
    }

    @Transactional(readOnly = true)
    public String getCustomPrompt(UUID sellerId) {
        Seller seller = sellerRepository.findById(sellerId)
                .orElseThrow(() -> new RuntimeException("Seller not found"));
        return compileEffectivePrompt(seller);
    }

    @Transactional(readOnly = true)
    public PromptResponse getPromptConfig(UUID sellerId) {
        Seller seller = sellerRepository.findById(sellerId)
                .orElseThrow(() -> new RuntimeException("Seller not found"));
        String rawPrompt = seller.getCustomPrompt() == null ? "" : seller.getCustomPrompt();
        Map<String, Object> studioConfig = parseStudioConfig(seller.getStudioConfigJson());
        Integer maxDiscount = seller.getMaxDiscountPercent();
        if (maxDiscount == null && studioConfig != null) {
            maxDiscount = extractMaxDiscountFromMap(studioConfig);
        }
        return new PromptResponse(rawPrompt, maxDiscount, studioConfig, seller.getUpdatedAt());
    }

    @Transactional(readOnly = true)
    public PromptResponse getInternalPromptConfig(UUID sellerId) {
        Seller seller = sellerRepository.findById(sellerId)
                .orElseThrow(() -> new RuntimeException("Seller not found"));
        Map<String, Object> studioConfig = parseStudioConfig(seller.getStudioConfigJson());
        Integer maxDiscount = seller.getMaxDiscountPercent();
        if (maxDiscount == null && studioConfig != null) {
            maxDiscount = extractMaxDiscountFromMap(studioConfig);
        }
        return new PromptResponse(compileEffectivePrompt(seller), maxDiscount, null, seller.getUpdatedAt());
    }

    @Transactional
    public void updateCustomPrompt(UUID sellerId, String customPrompt) {
        Seller seller = sellerRepository.findById(sellerId)
                .orElseThrow(() -> new RuntimeException("Seller not found"));
        seller.setCustomPrompt(normalizeCustomPrompt(customPrompt));
        sellerRepository.save(seller);
    }

    @Transactional
    public void updatePromptConfig(UUID sellerId, UpdatePromptRequest request) {
        if (request == null) {
            return;
        }
        Seller seller = sellerRepository.findById(sellerId)
                .orElseThrow(() -> new RuntimeException("Seller not found"));
        seller.setCustomPrompt(normalizeCustomPrompt(request.customPrompt()));

        Integer resolvedMaxDiscount = request.maxDiscountPercent();
        Map<String, Object> sanitizedStudio = sanitizeStudioConfig(request.studioConfig());
        if (resolvedMaxDiscount == null && sanitizedStudio != null) {
            resolvedMaxDiscount = extractMaxDiscountFromMap(sanitizedStudio);
        }
        if (resolvedMaxDiscount != null) {
            int clamped = Math.max(0, Math.min(MAX_PERMITTED_DISCOUNT_PERCENT, resolvedMaxDiscount));
            seller.setMaxDiscountPercent(clamped);
            if (sanitizedStudio != null) {
                sanitizedStudio.put("maxDiscount", clamped);
            }
        }
        if (sanitizedStudio != null) {
            try {
                seller.setStudioConfigJson(objectMapper.writeValueAsString(sanitizedStudio));
            } catch (Exception ignored) {
                // Keep previous studioConfigJson if serialization fails
            }
        }
        sellerRepository.save(seller);
    }

    private String compileEffectivePrompt(Seller seller) {
        String basePrompt = seller.getCustomPrompt() == null ? "" : seller.getCustomPrompt().trim();
        Map<String, Object> studio = parseStudioConfig(seller.getStudioConfigJson());
        Integer maxDiscount = seller.getMaxDiscountPercent();
        if (maxDiscount == null && studio != null) {
            maxDiscount = extractMaxDiscountFromMap(studio);
        }

        if ((studio == null || studio.isEmpty()) && maxDiscount == null) {
            return basePrompt;
        }

        List<String> lines = new ArrayList<>();
        if (StringUtils.hasText(basePrompt)) {
            lines.add(basePrompt);
        }

        if (studio != null && !studio.isEmpty()) {
            String agentName = stringField(studio, "agentName");
            if (StringUtils.hasText(agentName)) {
                lines.add("Nom de l'assistant / اسم المساعد: " + agentName);
            }
            String tone = stringField(studio, "tone");
            if (StringUtils.hasText(tone)) {
                lines.add("Ton de réponse / نبرة الرد: " + tone);
            }
            String deliveryInfo = stringField(studio, "deliveryInfo");
            if (StringUtils.hasText(deliveryInfo) && !basePrompt.contains(deliveryInfo)) {
                lines.add("Livraison & Frais / التوصيل: " + deliveryInfo);
            }
            String codRules = stringField(studio, "codRules");
            if (StringUtils.hasText(codRules) && !basePrompt.contains(codRules)) {
                lines.add("Conditions COD / شروط الدفع عند الاستلام: " + codRules);
            }
            String returnPolicy = stringField(studio, "returnPolicy");
            if (StringUtils.hasText(returnPolicy) && !basePrompt.contains(returnPolicy)) {
                lines.add("Retours & Échanges / الإرجاع والاستبدال: " + returnPolicy);
            }
            String openingHours = stringField(studio, "openingHours");
            if (StringUtils.hasText(openingHours) && !basePrompt.contains(openingHours)) {
                lines.add("Horaires / أوقات العمل: " + openingHours);
            }
            String faqs = stringField(studio, "faqs");
            if (StringUtils.hasText(faqs) && !basePrompt.contains(faqs)) {
                lines.add("FAQ & Infos boutique / معلومات إضافية: " + faqs);
            }
            String avoidTopics = stringField(studio, "avoidTopics");
            if (StringUtils.hasText(avoidTopics) && !basePrompt.contains(avoidTopics)) {
                lines.add("Sujets à éviter / مواضيع يجب تجنبها: " + avoidTopics);
            }
        }

        if (maxDiscount != null) {
            int clamped = Math.max(0, Math.min(MAX_PERMITTED_DISCOUNT_PERCENT, maxDiscount));
            lines.add("[MAX_DISCOUNT_PERCENT: " + clamped + "%]");
            if (clamped > 0) {
                lines.add("Remise maximale autorisée: " + clamped + "% (مسموح بمنح تخفيض يصل إلى " + clamped + "% عند طلب الزبون).");
            } else {
                lines.add("Remise maximale autorisée: 0% (الأسعار ثابتة ولا يُسمح بأي تخفيض).");
            }
        }

        String compiled = String.join("\n", lines).trim();
        return compiled.length() > 3800 ? compiled.substring(0, 3800) : compiled;
    }

    private Map<String, Object> parseStudioConfig(String json) {
        if (!StringUtils.hasText(json)) {
            return null;
        }
        try {
            return objectMapper.readValue(json, MAP_TYPE);
        } catch (Exception e) {
            return null;
        }
    }

    private static Map<String, Object> sanitizeStudioConfig(Map<String, Object> raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : raw.entrySet()) {
            if (entry.getKey() == null) continue;
            Object val = entry.getValue();
            if (val instanceof String str) {
                out.put(entry.getKey(), str.length() > 1000 ? str.substring(0, 1000).trim() : str.trim());
            } else if (val instanceof Boolean || val instanceof Number) {
                out.put(entry.getKey(), val);
            }
        }
        return out.isEmpty() ? Collections.emptyMap() : out;
    }

    private static Integer extractMaxDiscountFromMap(Map<String, Object> map) {
        if (map == null) return null;
        Object raw = map.containsKey("maxDiscountPercent") ? map.get("maxDiscountPercent") : map.get("maxDiscount");
        if (raw instanceof Number num) {
            return Math.max(0, Math.min(MAX_PERMITTED_DISCOUNT_PERCENT, num.intValue()));
        }
        if (raw instanceof String str && StringUtils.hasText(str)) {
            try {
                return Math.max(0, Math.min(MAX_PERMITTED_DISCOUNT_PERCENT, Integer.parseInt(str.trim())));
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static String stringField(Map<String, Object> map, String key) {
        Object val = map.get(key);
        return val instanceof String s ? s.trim() : "";
    }

    private static String normalizeCustomPrompt(String customPrompt) {
        if (!StringUtils.hasText(customPrompt)) {
            return null;
        }
        return customPrompt.trim();
    }
}
