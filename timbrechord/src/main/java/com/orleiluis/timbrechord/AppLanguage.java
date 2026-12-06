package com.orleiluis.timbrechord;

import android.app.Activity;
import android.app.LocaleManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.os.Build;
import android.os.LocaleList;

import java.util.Locale;

/**
 * Idioma do app (inglês ou português), igual para o Apk do Músico e o Timbre Chord.
 *
 * "" segue o idioma do aparelho (português em aparelhos em português, inglês nos demais).
 * No Android 13 ou mais novo usa o idioma por app do sistema (também aparece nas configurações do Android).
 * Nos mais antigos guarda a escolha e aplica em cada tela e serviço por attachBaseContext.
 */
public final class AppLanguage {
    public static final String SYSTEM = "";
    public static final String ENGLISH = "en";
    public static final String PORTUGUESE = "pt";

    private static final String PREFS = "app_language";
    private static final String KEY = "lang";

    private AppLanguage() {}

    private static boolean systemManaged() {
        return Build.VERSION.SDK_INT >= 33;
    }

    /** Idioma escolhido: SYSTEM, ENGLISH ou PORTUGUESE. */
    public static String get(Context context) {
        if (systemManaged()) {
            LocaleManager lm = context.getSystemService(LocaleManager.class);
            LocaleList list = lm != null ? lm.getApplicationLocales() : LocaleList.getEmptyLocaleList();
            if (list.isEmpty()) return SYSTEM;
            return normalize(list.get(0).getLanguage());
        }
        SharedPreferences prefs = context.getApplicationContext() != null
                ? context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                : context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        return normalize(prefs.getString(KEY, SYSTEM));
    }

    private static String normalize(String tag) {
        if (tag == null) return SYSTEM;
        if (tag.startsWith("pt")) return PORTUGUESE;
        if (tag.startsWith("en")) return ENGLISH;
        return SYSTEM;
    }

    /**
     * Troca o idioma. No Android 13+ o sistema refaz as telas sozinho.
     * Nos mais antigos o app reabre do zero, para todos os textos (inclusive os já carregados) mudarem.
     */
    public static void set(Activity activity, String tag) {
        String clean = normalize(tag);
        if (clean.equals(get(activity))) return;
        if (systemManaged()) {
            LocaleManager lm = activity.getSystemService(LocaleManager.class);
            if (lm != null) {
                lm.setApplicationLocales(clean.isEmpty()
                        ? LocaleList.getEmptyLocaleList()
                        : LocaleList.forLanguageTags(clean));
            }
            return;
        }
        activity.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY, clean).commit();
        Intent restart = activity.getPackageManager().getLaunchIntentForPackage(activity.getPackageName());
        if (restart != null) {
            restart.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            activity.startActivity(restart);
        }
        activity.finishAffinity();
        Runtime.getRuntime().exit(0);
    }

    /** Use em attachBaseContext de telas, serviços e do Application (Android 12 ou mais antigo). */
    public static Context wrap(Context base) {
        if (systemManaged()) return base;
        String tag = get(base);
        if (tag.isEmpty()) return base;
        Locale locale = new Locale(tag);
        Locale.setDefault(locale);
        Configuration config = new Configuration(base.getResources().getConfiguration());
        config.setLocale(locale);
        config.setLocales(new LocaleList(locale));
        return base.createConfigurationContext(config);
    }
}
