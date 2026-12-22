package com.proxyandroid.panel

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlin.math.roundToInt

// Mostra o FPS do Free Fire no canto inferior esquerdo, atualizando a cada 1 segundo.
// Lê os quadros direto do processo do jogo (dumpsys gfxinfo framestats, pelo Shizuku).
// Não usa captura/espelhamento de tela, então não briga com nenhum app de gravação de tela.
class FpsService : Service() {

    companion object {
        @Volatile var rodando = false
        @Volatile var pacoteAtual: String? = null

        private const val CANAL = "fps"
        private const val ID_NOTIF = 4201

        fun iniciar(ctx: Context) {
            ContextCompat.startForegroundService(ctx, Intent(ctx, FpsService::class.java))
        }

        fun parar(ctx: Context) {
            ctx.stopService(Intent(ctx, FpsService::class.java))
        }
    }

    private class Medida(val fps: Int, val ref: Long)

    private val ui = Handler(Looper.getMainLooper())
    private var janela: WindowManager? = null
    private var texto: TextView? = null
    @Volatile private var ativo = false
    private var fio: Thread? = null
    private var pacoteCache: String? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.getBooleanExtra("parar", false) == true) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!ativo) {
            iniciarForeground()
            if (!criarOverlay()) {
                stopSelf()
                return START_NOT_STICKY
            }
            ativo = true
            rodando = true
            fio = Thread { laco() }.also {
                it.isDaemon = true
                it.start()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        ativo = false
        rodando = false
        pacoteAtual = null
        fio?.interrupt()
        try {
            texto?.let { janela?.removeView(it) }
        } catch (e: Exception) {
        }
        texto = null
        super.onDestroy()
    }

    // ---------- Notificação (obrigatória para manter o serviço vivo) ----------
    private fun iniciarForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(CANAL, "FPS na tela", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val abrir = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val parar = PendingIntent.getService(
            this, 1, Intent(this, FpsService::class.java).putExtra("parar", true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notif = NotificationCompat.Builder(this, CANAL)
            .setSmallIcon(R.drawable.ic_turbo_fg)
            .setContentTitle("Mostrando FPS")
            .setContentText("Toque em Parar para esconder o contador")
            .setContentIntent(abrir)
            .addAction(0, "Parar", parar)
            .setOngoing(true)
            .build()
        ServiceCompat.startForeground(this, ID_NOTIF, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
    }

    // ---------- Texto na tela ----------
    private fun criarOverlay(): Boolean {
        if (!Settings.canDrawOverlays(this)) return false
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d + 0.5f).toInt()

        val tv = TextView(this).apply {
            text = "FPS --"
            textSize = 14f
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            setShadowLayer(5f, 1f, 1f, Color.BLACK)
        }

        @Suppress("DEPRECATION")
        val tipo = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else WindowManager.LayoutParams.TYPE_PHONE

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            tipo,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.START
            x = dp(22)
            y = 0
        }

        return try {
            janela = getSystemService(Context.WINDOW_SERVICE) as WindowManager
            janela?.addView(tv, lp)
            texto = tv
            true
        } catch (e: Exception) {
            false
        }
    }

    // ---------- Medição ----------
    private fun laco() {
        while (ativo) {
            val t0 = SystemClock.elapsedRealtime()
            val fps: Int? = try {
                amostrar()
            } catch (e: Throwable) {
                null
            }
            ui.post { texto?.text = if (fps == null) "FPS --" else "FPS $fps" }
            val dormir = 1000 - (SystemClock.elapsedRealtime() - t0)
            if (dormir > 0) {
                try {
                    Thread.sleep(dormir)
                } catch (e: InterruptedException) {
                    break
                }
            }
        }
    }

    // Devolve o FPS atual, 0 se o jogo existe mas não há quadros novos, ou null se nenhum dos dois jogos foi achado
    private fun amostrar(): Int? {
        pacoteCache?.let { pkg ->
            val m = medir(pkg)
            if (m != null) {
                pacoteAtual = pkg
                return m.fps
            }
        }

        // Sem quadros no pacote atual: procura de novo entre Free Fire e Free Fire MAX
        var melhor: String? = null
        var melhorFps = -1
        for (pkg in listOf(FREE_FIRE_PKG, FREE_FIRE_MAX_PKG)) {
            val m = medir(pkg) ?: continue
            if (m.fps > melhorFps) {
                melhorFps = m.fps
                melhor = pkg
            }
        }
        pacoteCache = melhor
        pacoteAtual = melhor
        return if (melhor == null) null else melhorFps
    }

    // Lê os horários dos últimos quadros desenhados pelo app (dumpsys gfxinfo <pkg> framestats)
    // e conta quantos caíram no último segundo. Não precisa de captura/espelhamento de tela.
    private fun medir(pkg: String): Medida? {
        val r = ShizukuShell.rodar("dumpsys gfxinfo $pkg framestats")
        if (r.codigo != 0 || r.texto.isBlank()) return null
        if (r.texto.contains("No process found", true) || r.texto.contains("not found", true)) return null

        val linhas = r.texto.lines()
        val tempos = ArrayList<Long>()
        var dentroDoBloco = false
        for (linha in linhas) {
            val l = linha.trim()
            if (l == "---PROFILEDATA---") {
                dentroDoBloco = !dentroDoBloco
                continue
            }
            if (!dentroDoBloco) continue
            if (l.isEmpty() || !l[0].isDigit()) continue // pula a linha de cabeçalho (nomes das colunas)
            val col = l.split(",")
            if (col.size < 3) continue
            val vsync = col[1].toLongOrNull() ?: continue
            if (vsync > 0L) tempos += vsync
        }

        if (tempos.isEmpty()) return if (dentroDoBloco || linhas.any { it.contains(pkg) }) Medida(0, 0L) else null

        tempos.sort()
        val ref = tempos.last()
        val ultimoSegundo = tempos.filter { it > ref - 1_000_000_000L }
        val fps = if (ultimoSegundo.size == tempos.size && ultimoSegundo.size >= 2) {
            // todos os quadros coletados couberam em menos de 1 s (FPS alto): calcula pela duração real
            val span = ultimoSegundo.last() - ultimoSegundo.first()
            if (span > 0) ((ultimoSegundo.size - 1) * 1_000_000_000.0 / span).roundToInt() else ultimoSegundo.size
        } else {
            ultimoSegundo.size
        }
        return Medida(fps, ref)
    }
}
