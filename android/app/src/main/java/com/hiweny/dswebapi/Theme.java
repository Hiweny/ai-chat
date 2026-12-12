package com.hiweny.dswebapi;

import android.content.Context;

/** 极简配色：深/浅两套，全部用整型 ARGB。 */
final class Theme {
    final boolean dark;

    private Theme(boolean dark) { this.dark = dark; }

    /** 网页里手动选的主题会覆盖系统值（null = 跟随系统）。 */
    static volatile Boolean forceDark = null;

    /** 系统真实的深浅（不看 forceDark），用来告诉网页「跟随系统」该取哪个值。 */
    static boolean systemDark(Context ctx) {
        return (ctx.getResources().getConfiguration().uiMode & 48) == 32;
    }

    static Theme of(Context ctx) {
        boolean dark;
        if (forceDark != null) dark = forceDark;
        else dark = (ctx.getResources().getConfiguration().uiMode & 48) == 32;
        return new Theme(dark);
    }

    int bg() { return dark ? 0xFF121216 : 0xFFF8F7F4; }
    int headerBg() { return dark ? 0xFF1C1C20 : 0xFFFFFFFF; }
    int cardBg() { return dark ? 0xFF1E1E22 : 0xFFFFFFFF; }
    int text() { return dark ? 0xFFF0F0F5 : 0xFF2C2C2E; }
    int textSub() { return dark ? 0xFFA0A0A5 : 0xFF6E6E73; }
    int accent() { return dark ? 0xFF5B9BF0 : 0xFF2D78DC; }
    int accentSoft() { return dark ? 0x335B9BF0 : 0x192D78DC; }
    int divider() { return dark ? 0x1FFFFFFF : 0x0F000000; }
    int btnBg() { return dark ? 0xFF26262B : 0xFFFFFFFF; }
    int btnStroke() { return dark ? 0xFF33333A : 0x1A000000; }
    int green() { return dark ? 0xFF4ADE80 : 0xFF16A34A; }
    int red() { return dark ? 0xFFF87171 : 0xFFDC2626; }
    int amber() { return 0xFFF59E0B; }
}
