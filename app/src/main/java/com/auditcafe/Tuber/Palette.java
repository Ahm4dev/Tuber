package com.auditcafe.Tuber;

import android.graphics.Color;

/** Colours of the app's own controls, chosen to sit well on the page's background. */
final class Palette {
    static final int ACCENT = 0xFFE5283A;

    final int background;
    final boolean dark;
    final int ink;
    final int muted;
    /** The accent, bright enough for this background. */
    final int accent;
    /** Of sheets and other things that lie on the page. */
    final int raised;

    Palette(int background) {
        this.background = background;
        dark = Color.luminance(background) < 0.4f;
        ink = dark ? 0xFFF2F2F2 : 0xFF161616;
        muted = dark ? 0xFFA0A0A4 : 0xFF6C6C72;
        raised = dark ? 0xFF212124 : 0xFFFFFFFF;
        accent = dark ? 0xFFFF4A58 : ACCENT;
    }
}
