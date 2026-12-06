package com.apkdomusico

import com.orleiluis.timbrechord.Tr
import android.app.Application
import android.content.Context
import com.orleiluis.timbrechord.AppLanguage

/** Aplica o idioma escolhido também aos textos criados fora das telas (mensagens, notificações). */
class MusicoApp : Application() {
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(AppLanguage.wrap(base))
    }

    override fun onCreate() {
        super.onCreate()
        Tr.init(this)
    }
}
