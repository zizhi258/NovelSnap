package com.zizhi258.novelsnap

import android.content.Context

object Prefs {
    private const val FILE = "novelsnap_prefs"
    private const val KEY_SERVER_URL = "server_url"
    private const val KEY_PLAN = "plan"
    private const val KEY_FACE_LORA = "face_lora"
    private const val KEY_FACE_WEIGHT = "face_weight"
    private const val KEY_TEMPLATE = "prompt_template"

    private fun sp(ctx: Context) = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun getServerUrl(ctx: Context): String =
        sp(ctx).getString(KEY_SERVER_URL, "http://192.168.1.100:8765")?.trim().orEmpty()

    fun setServerUrl(ctx: Context, url: String) {
        sp(ctx).edit().putString(KEY_SERVER_URL, url.trim().trimEnd('/')).apply()
    }

    fun getPlan(ctx: Context): String = sp(ctx).getString(KEY_PLAN, "fast") ?: "fast"

    fun setPlan(ctx: Context, plan: String) {
        sp(ctx).edit().putString(KEY_PLAN, plan).apply()
    }

    fun getFaceLora(ctx: Context): String = sp(ctx).getString(KEY_FACE_LORA, "") ?: ""

    fun setFaceLora(ctx: Context, file: String) {
        sp(ctx).edit().putString(KEY_FACE_LORA, file).apply()
    }

    fun getFaceWeight(ctx: Context): Float = sp(ctx).getFloat(KEY_FACE_WEIGHT, 0.7f)

    fun setFaceWeight(ctx: Context, weight: Float) {
        sp(ctx).edit().putFloat(KEY_FACE_WEIGHT, weight).apply()
    }

    fun getTemplate(ctx: Context): String = sp(ctx).getString(KEY_TEMPLATE, "standard") ?: "standard"

    fun setTemplate(ctx: Context, template: String) {
        sp(ctx).edit().putString(KEY_TEMPLATE, template).apply()
    }
}
