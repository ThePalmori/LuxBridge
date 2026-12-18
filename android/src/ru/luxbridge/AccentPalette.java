package ru.luxbridge;

import android.graphics.Color;

enum AccentPalette {
    BLUE("blue", "Синий", 0xff315fc1, 0xffacc7ff),
    VIOLET("violet", "Фиолетовый", 0xff6747ad, 0xffd2bbff),
    TEAL("teal", "Бирюзовый", 0xff006d74, 0xff79d6dd),
    AMBER("amber", "Янтарный", 0xff8a550e, 0xfff2c079);

    final String key;
    final String label;
    private final int light;
    private final int dark;

    AccentPalette(String key, String label, int light, int dark) {
        this.key = key;
        this.label = label;
        this.light = light;
        this.dark = dark;
    }

    static AccentPalette fromKey(String key) {
        for (AccentPalette palette : values()) {
            if (palette.key.equals(key)) return palette;
        }
        return BLUE;
    }

    int color(boolean night) {
        return night ? dark : light;
    }

    int tint(int surface, boolean night, float amount) {
        int accent = color(night);
        return Color.rgb(mix(Color.red(surface), Color.red(accent), amount),
                mix(Color.green(surface), Color.green(accent), amount),
                mix(Color.blue(surface), Color.blue(accent), amount));
    }

    private static int mix(int surface, int accent, float amount) {
        return Math.round(surface + (accent - surface) * amount);
    }
}
