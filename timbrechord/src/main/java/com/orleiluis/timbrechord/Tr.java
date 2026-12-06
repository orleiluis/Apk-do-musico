package com.orleiluis.timbrechord;

import android.content.Context;
import android.content.res.Configuration;

/**
 * Textos do Timbre Chord em português ou inglês, conforme o idioma escolhido no app
 * (ou o do aparelho). Uso: Tr.t("texto em português", "text in English").
 */
public final class Tr {
    private static volatile boolean pt = true;

    private Tr() {}

    /** Chame no onCreate de cada tela e serviço, depois do attachBaseContext. */
    public static void init(Context context) {
        Configuration c = context.getResources().getConfiguration();
        String lang = c.getLocales().isEmpty() ? "" : c.getLocales().get(0).getLanguage();
        pt = "pt".equals(lang);
    }

    public static boolean isPortuguese() {
        return pt;
    }

    public static String t(String portuguese, String english) {
        return pt ? portuguese : english;
    }
}
