package io.github.indr1dc0ld.rssintel

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import org.json.JSONArray
import org.json.JSONObject

/**
 * Il widget: quante segnalazioni nuove, quando si e' raccolto, tre titoli. Prima quelli delle
 * allerte ancora da vedere, poi gli ultimi delle fonti mirate. Lo aggiorna la sentinella.
 */
class Widget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) { disegna(ctx); Sentinella.subito(ctx) }

    companion object {
        private val RIGHE = listOf(R.id.w_r1, R.id.w_r2, R.id.w_r3)
        private fun p(ctx: Context) = ctx.getSharedPreferences("widget", Context.MODE_PRIVATE)

        fun aggiorna(ctx: Context, j: JSONObject) {
            // I colpi arrivano una volta sola: quelli gia' in vetrina restano finche' c'e' qualcosa di nuovo.
            val vecchi = if (j.int("unseen") > 0) JSONArray(p(ctx).getString("colpi", "[]")).oggetti() else emptyList()
            val colpi = (j.arr("hits").oggetti().map { h -> riga(h.obj("item"), h.int("hit"), h.str("watch")) } + vecchi).take(3)
            p(ctx).edit().putString("colpi", JSONArray(colpi).toString()).putString("ultimi", JSONArray(j.arr("top").oggetti().map { riga(it, 0, "") }).toString())
                .putInt("nuove", j.int("unseen")).putLong("raccolta", j.long("last_fetch")).apply()
            disegna(ctx)
        }
        fun nuove(ctx: Context, n: Int) { p(ctx).edit().putInt("nuove", n).apply { if (n == 0) putString("colpi", "[]") }.apply(); disegna(ctx) }
        fun spento(ctx: Context) { p(ctx).edit().clear().apply(); disegna(ctx) }

        private fun riga(a: JSONObject, hit: Int, allerta: String) = JSONObject().put("id", a.int("id")).put("titolo", a.str("title")).put("hit", hit).put("allerta", allerta)

        private fun disegna(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx) ?: return
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, Widget::class.java))
            if (ids.isEmpty()) return
            val pr = p(ctx)
            val nuove = pr.getInt("nuove", 0)
            val voci = (JSONArray(pr.getString("colpi", "[]")).oggetti() + JSONArray(pr.getString("ultimi", "[]")).oggetti()).distinctBy { it.int("id") }
            val v = RemoteViews(ctx.packageName, R.layout.widget)
            v.setTextViewText(R.id.w_nuove, if (nuove > 0) quanti(nuove, "nuova", "nuove") else "")
            v.setTextViewText(R.id.w_quando, when { !pr.contains("raccolta") -> "Apri l'app per collegarti"; else -> "raccolta " + quando(pr.getLong("raccolta", 0)) })
            RIGHE.forEachIndexed { i, id ->
                val x = voci.getOrNull(i)
                v.setViewVisibility(id, if (x == null) View.INVISIBLE else View.VISIBLE)
                if (x != null) {
                    v.setTextViewText(id, (if (x.int("hit") > 0) "● " else "") + x.str("titolo"))
                    v.setOnClickPendingIntent(id, tocco(ctx, 10 + i) { putExtra("articolo", x.int("id")).putExtra("titolo", x.str("titolo")).putExtra("hit", x.int("hit")) })
                }
            }
            v.setOnClickPendingIntent(R.id.w_radice, tocco(ctx, 9) { if (nuove > 0) putExtra("vai", "novita") })
            mgr.updateAppWidget(ids, v)
        }

        private fun tocco(ctx: Context, n: Int, f: Intent.() -> Unit) = PendingIntent.getActivity(ctx, n,
            Intent(ctx, MainActivity::class.java).setAction("widget-$n").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP).apply(f),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }
}
