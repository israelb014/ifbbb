package com.ibfix.ifbbb

import android.app.Application
import com.ibfix.ifbbb.data.Catalog
import com.ibfix.ifbbb.data.Repo

class IfbbbApp : Application() {
    lateinit var repo: Repo; private set
    lateinit var services: AppServices; private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        Catalog.load(this)
        repo = Repo(this)
        services = com.ibfix.ifbbb.engine.EngineServices(this, repo)
        services.ensureServiceRunning(this)
    }

    companion object { lateinit var instance: IfbbbApp; private set }
}
