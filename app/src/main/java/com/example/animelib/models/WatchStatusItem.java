package com.example.animelib.models;

import java.util.Arrays;
import java.util.List;

public class WatchStatusItem {
    public static final List<WatchStatusItem> STATUS_ITEMS = Arrays.asList(
            new WatchStatusItem("Смотрю", 21, "#ff9b40"),
            new WatchStatusItem("Запланировано", 22, "#2196f3"),
            new WatchStatusItem("Брошено", 23, "#f3382a"),
            new WatchStatusItem("Просмотрено", 24, "#3cce7b"),
            new WatchStatusItem("Любимые", 25, "#ff6666"),
            new WatchStatusItem("Пересматриваю", 26, "#ff6666"),
            new WatchStatusItem("Отложено", 27, "#ff6666"),
            new WatchStatusItem("Другое", 28, "#888888")
    );

    public static WatchStatusItem getStatusById(Object id) {
        if (id == null) return null;
        for (WatchStatusItem item : STATUS_ITEMS) {
            if (item.getId().equals(id)) {
                return item;
            }
            if (id instanceof Number && item.getId() instanceof Number) {
                if (((Number) id).intValue() == ((Number) item.getId()).intValue()) {
                    return item;
                }
            }
            if (id instanceof String) {
                String strId = (String) id;
                if (item.getId() instanceof String && strId.equalsIgnoreCase((String) item.getId())) {
                    return item;
                }
                if ("other".equalsIgnoreCase(strId) && Integer.valueOf(28).equals(item.getId())) {
                    return item;
                }
            }
        }
        return null;
    }

    private final String label;
    private final Object id; // Integer (e.g. 21..27) or String ("other")
    private final String colorHex;

    public WatchStatusItem(String label, Object id, String colorHex) {
        this.label = label;
        this.id = id;
        this.colorHex = colorHex;
    }

    public String getLabel() {
        return label;
    }

    public Object getId() {
        return id;
    }

    public String getColorHex() {
        return colorHex;
    }
}
