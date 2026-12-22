package com.proxyandroid.panel

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

// Treino de mira: um alvo aparece, você puxa o dedo e a mira anda "dedo x sensibilidade".
// No fim o app mede se você costuma PASSAR do alvo ou FICAR CURTO e sugere quanto mudar a sensibilidade.
// Não usa Shizuku nem mexe no sistema: é só uma ferramenta de medição.
class CalibraMiraActivity : BaseUi() {

    private lateinit var mira: MiraView
    private lateinit var info: TextView
    private lateinit var sensTexto: TextView
    private var sens = 1.0f

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = fundo
        window.navigationBarColor = fundo

        val col = vbox().apply {
            setBackgroundColor(fundo)
            setPadding(dp(16), dp(32), dp(16), dp(16))
        }
        col.addView(label("Calibrar mira", 22f, Color.WHITE, true))
        info = label(
            "Puxe o dedo para levar a mira (verde) até o alvo (vermelho) e solte. São 10 rodadas. " +
                "Use o mesmo jeito de puxar que você usa no jogo.",
            12f, mudo
        ).apply { setPadding(0, dp(4), 0, dp(10)) }
        col.addView(info, lp(MATCH, WRAP))

        mira = MiraView(this) { resultado -> mostrarResultado(resultado) }
        col.addView(mira, lp(MATCH, 0, 1f))

        val linha = hbox().apply { setPadding(0, dp(12), 0, 0) }
        linha.addView(botao("−", false) { mudarSens(-0.1f) }, lp(dp(52), dp(48)))
        sensTexto = label("", 14f, Color.WHITE, true).apply { gravity = android.view.Gravity.CENTER }
        linha.addView(sensTexto, lp(0, WRAP, 1f))
        linha.addView(botao("+", false) { mudarSens(0.1f) }, lp(dp(52), dp(48)))
        col.addView(linha, lp(MATCH, WRAP))
        col.addView(
            botao("REINICIAR TREINO", true) { mira.reiniciar() },
            lp(MATCH, dp(48)).apply { topMargin = dp(10) }
        )
        setContentView(col)
        atualizarSens()
    }

    private fun mudarSens(delta: Float) {
        sens = (Math.round((sens + delta) * 10) / 10f).coerceIn(0.3f, 3.0f)
        atualizarSens()
        mira.reiniciar()
    }

    private fun atualizarSens() {
        sensTexto.text = "Sensibilidade de teste: x" + String.format(java.util.Locale.US, "%.1f", sens)
        mira.sens = sens
    }

    private fun mostrarResultado(r: ResultadoMira) {
        val txt = StringBuilder()
        txt.append("Acertos: ${r.acertos} de ${r.validas}\n")
        txt.append("Alcance médio: ${(r.razao * 100).toInt()}% da distância do alvo\n")
        txt.append("Desvio lateral médio: ${(r.lateral * 100).toInt()}%\n\n")
        when {
            r.validas < 4 -> txt.append("Poucas rodadas válidas. Puxe o dedo até o alvo e tente de novo.")
            r.razao > 1.10f -> {
                val fator = 1f / r.razao
                txt.append("Você está PASSANDO do alvo (ficou ${((r.razao - 1) * 100).toInt()}% além).\n")
                txt.append("Sugestão: baixe a sensibilidade da mira para cerca de ${(fator * 100).toInt()}% do valor atual ")
                txt.append("(ex.: se está em 100, teste ${(100 * fator).toInt()}).")
            }
            r.razao < 0.90f -> {
                val fator = 1f / r.razao
                txt.append("Você está FICANDO CURTO (${((1 - r.razao) * 100).toInt()}% antes do alvo).\n")
                txt.append("Sugestão: suba a sensibilidade da mira para cerca de ${(fator * 100).toInt()}% do valor atual ")
                txt.append("(ex.: se está em 100, teste ${(100 * fator).toInt().coerceAtMost(200)}).")
            }
            else -> txt.append("Boa calibragem: você está parando em cima do alvo. Mantenha essa sensibilidade.")
        }
        if (r.validas >= 4 && r.lateral > 0.18f) {
            txt.append("\n\nO dedo está desviando para os lados: isso é mais técnica/pegada do que sensibilidade.")
        }
        txt.append("\n\nObs.: o teste mede o SEU movimento nesta sensibilidade relativa. Use a sugestão como ")
        txt.append("porcentagem de ajuste no controle de sensibilidade do Free Fire e refaça o treino.")
        AlertDialog.Builder(this)
            .setTitle("Resultado da calibragem")
            .setMessage(txt.toString())
            .setPositiveButton("OK", null)
            .setNeutralButton("Treinar de novo") { _, _ -> mira.reiniciar() }
            .show()
    }
}

internal class ResultadoMira(val acertos: Int, val validas: Int, val razao: Float, val lateral: Float)

@SuppressLint("ViewConstructor")
internal class MiraView(ctx: Context, private val aoTerminar: (ResultadoMira) -> Unit) : View(ctx) {

    var sens = 1.0f

    private val d = ctx.resources.displayMetrics.density
    private val total = 10
    private val raioAlvo = 26f * d

    private var rodada = 0
    private var acertos = 0
    private var validas = 0
    private var somaRazao = 0f
    private var somaLateral = 0f

    private var cx = 0f
    private var cy = 0f
    private var alvoX = 0f
    private var alvoY = 0f
    private var miraX = 0f
    private var miraY = 0f
    private var downX = 0f
    private var downY = 0f
    private var puxando = false
    private var bloqueado = false
    private var ultimoAcerto: Boolean? = null

    private val tinta = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rnd = java.util.Random()

    fun reiniciar() {
        rodada = 0; acertos = 0; validas = 0; somaRazao = 0f; somaLateral = 0f
        bloqueado = false; puxando = false; ultimoAcerto = null
        novoAlvo()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        cx = w / 2f; cy = h / 2f
        novoAlvo()
    }

    private fun novoAlvo() {
        val ang = rnd.nextDouble() * Math.PI * 2
        val dist = minOf(width, height) * 0.33f
        alvoX = cx + (cos(ang) * dist).toFloat()
        alvoY = cy + (sin(ang) * dist).toFloat()
        miraX = cx; miraY = cy
        invalidate()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (bloqueado) return true
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x; downY = ev.y; puxando = true
            }
            MotionEvent.ACTION_MOVE -> if (puxando) {
                miraX = (cx + (ev.x - downX) * sens).coerceIn(0f, width.toFloat())
                miraY = (cy + (ev.y - downY) * sens).coerceIn(0f, height.toFloat())
                invalidate()
            }
            MotionEvent.ACTION_UP -> if (puxando) {
                puxando = false
                avaliar()
            }
            MotionEvent.ACTION_CANCEL -> {
                puxando = false
                miraX = cx; miraY = cy
                invalidate()
            }
        }
        return true
    }

    private fun avaliar() {
        val vx = miraX - cx
        val vy = miraY - cy
        val tx = alvoX - cx
        val ty = alvoY - cy
        val len = hypot(tx, ty)
        if (hypot(vx, vy) < 8f * d || len <= 0f) {
            // quase não puxou: ignora a rodada
            miraX = cx; miraY = cy
            invalidate()
            return
        }
        val ux = tx / len
        val uy = ty / len
        val ao = vx * ux + vy * uy
        val lat = abs(vx * uy - vy * ux)
        validas++
        somaRazao += ao / len
        somaLateral += lat / len
        val acertou = hypot(miraX - alvoX, miraY - alvoY) <= raioAlvo
        if (acertou) acertos++
        ultimoAcerto = acertou
        rodada++
        bloqueado = true
        invalidate()
        postDelayed({
            if (rodada >= total) {
                val n = validas.coerceAtLeast(1)
                aoTerminar(ResultadoMira(acertos, validas, somaRazao / n, somaLateral / n))
                reiniciar()
            } else {
                ultimoAcerto = null
                bloqueado = false
                novoAlvo()
            }
        }, 450)
    }

    override fun onDraw(c: Canvas) {
        tinta.style = Paint.Style.FILL
        tinta.color = Color.parseColor("#0E0D14")
        c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), 16f * d, 16f * d, tinta)

        // centro (ponto de partida)
        tinta.color = Color.parseColor("#33FFFFFF")
        c.drawCircle(cx, cy, 4f * d, tinta)

        // alvo
        tinta.color = Color.parseColor("#55FF5A5A")
        c.drawCircle(alvoX, alvoY, raioAlvo, tinta)
        tinta.style = Paint.Style.STROKE
        tinta.strokeWidth = 2f * d
        tinta.color = Color.parseColor("#FF5A5A")
        c.drawCircle(alvoX, alvoY, raioAlvo, tinta)

        // mira
        val cor = when (ultimoAcerto) {
            true -> Color.parseColor("#32D278")
            false -> Color.parseColor("#FFC24B")
            null -> Color.parseColor("#32D278")
        }
        tinta.color = cor
        c.drawCircle(miraX, miraY, 12f * d, tinta)
        c.drawLine(miraX - 18f * d, miraY, miraX + 18f * d, miraY, tinta)
        c.drawLine(miraX, miraY - 18f * d, miraX, miraY + 18f * d, tinta)

        tinta.style = Paint.Style.FILL
        tinta.color = Color.parseColor("#918F99")
        tinta.textSize = 12f * d
        c.drawText("Rodada ${minOf(rodada + 1, total)}/$total   •   acertos $acertos", 14f * d, 22f * d, tinta)
    }
}
