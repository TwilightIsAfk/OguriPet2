package com.oguripet
import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.*
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.widget.*
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.Locale

class ChatActivity : Activity() {
  private lateinit var log: TextView
  private lateinit var input: EditText
  private lateinit var face: ImageView
  private lateinit var tts: TextToSpeech
  private var stt: SpeechRecognizer? = null
  private var voiceOk = false
  private var screen: String? = null
  companion object { private var busy = false; private var current: ChatActivity? = null }

  override fun onCreate(b: Bundle?) {
    super.onCreate(b)
    val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; fitsSystemWindows = true; setPadding(32, 16, 32, 16) }
    face = ImageView(this).apply { chibi(false) }
    log = TextView(this).apply { textSize = 16f; setTextIsSelectable(true) }
    input = EditText(this).apply { hint = t("Mensagem (/lembrar para memorizar)", "Message (/remember to memorize)") }
    val bar = LinearLayout(this)
    fun button(label: String, f: () -> Unit) = bar.addView(Button(this).apply { text = label; setOnClickListener { f() } }, LinearLayout.LayoutParams(0, -2, 1f))
    button(t("Enviar", "Send")) { send() }
    button(t("Falar", "Speak")) { listen() }
    button(t("Ler print", "Read shot")) { pick() }
    button(t("Fechar", "Close")) { finish() }
    root.addView(face, -1, 240)
    root.addView(ScrollView(this).apply { addView(log) }, LinearLayout.LayoutParams(-1, 450))
    root.addView(input); root.addView(bar); setContentView(root)
    window.setLayout(-1, -2); window.setGravity(android.view.Gravity.BOTTOM); setFinishOnTouchOutside(false)
    current = this
    tts = TextToSpeech(this) { s ->
      if (s != TextToSpeech.SUCCESS) return@TextToSpeech
      val offline = tts.voices?.firstOrNull { it.locale.language == "ja" && !it.isNetworkConnectionRequired }
      if (offline != null) { tts.voice = offline; voiceOk = true }
      tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
        override fun onStart(id: String?) { OverlayService.timer(0); talking(true) }
        override fun onDone(id: String?) { OverlayService.timer(1500); talking(false) }
        @Deprecated("Deprecated in Java") override fun onError(id: String?) = talking(false)
        override fun onStop(id: String?, interrupted: Boolean) { OverlayService.timer(1500); talking(false) }
      })
    }
    render()
    wake(intent)
  }
  private fun wake(i: Intent) { if (i.getBooleanExtra("listen", false)) { i.removeExtra("listen"); input.postDelayed({ listen() }, 600) } }
  override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); wake(intent) }
  override fun onStart() { super.onStart(); current = this; OverlayService.chat(true) }
  override fun onStop() { stt?.cancel(); OverlayService.chat(false); super.onStop() }
  override fun onResume() { super.onResume(); face.chibi(false); face.visibility = if (OverlayService.pet == null) android.view.View.VISIBLE else android.view.View.GONE; render() }
  private fun talking(on: Boolean) = runOnUiThread { face.chibi(on); OverlayService.pet?.chibi(on) }
  private fun render() {
    val h = History.all(this)
    log.text = (maxOf(0, h.length() - 6) until h.length()).joinToString("\n\n") {
      val m = h.getJSONObject(it); (if (m.getString("r") == "user") t("Você: ", "You: ") else "$charName: ") + m.getString("t")
    }
    if (busy) log.append("\n\n" + t("$charName está pensando…", "$charName is thinking…"))
    (log.parent as? ScrollView)?.let { s -> s.post { s.fullScroll(ScrollView.FOCUS_DOWN) } }
  }
  private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
  private fun send() {
    val q = input.text.toString().trim()
    if (q.isEmpty() || busy) return
    if (q.startsWith("/lembrar ") || q.startsWith("/remember ")) {
      prefs.edit().putString(key("memory"), prefs.getString(key("memory"), "") + q.substringAfter(' ') + "\n").apply()
      input.setText(""); toast(t("Memorizado", "Remembered")); return
    }
    busy = true; input.setText(""); History.add(this, "user", q); render()
    val app = applicationContext; val id = charId; val shot = screen; screen = null
    Llm.worker.execute {
      val r = Llm.reply(app, shot)
      if (r != null) History.add(app, "assistant", r.first, id)
      runOnUiThread {
        busy = false
        if (r != null && app.charId == id) OverlayService.say(r.first)
        val chat = current ?: return@runOnUiThread
        chat.render()
        if (r == null) chat.toast(chat.t("Falhou. Envie uma mensagem menor ou confira o modelo.", "Failed. Send a shorter message or check the model."))
        else if (app.charId == id) chat.speak(r.second)
      }
    }
  }
  private fun speak(ja: String) {
    if (ja.isEmpty()) return
    if (!voiceOk) return toast(t("Instale a voz japonesa offline no Android.", "Install the offline Japanese voice in Android."))
    tts.setSpeechRate(prefs.getInt(key("rate"), 90) / 100f)
    tts.setPitch(prefs.getInt(key("pitch"), 100) / 100f)
    val p = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, prefs.getInt("volume", 80) / 100f) }
    tts.speak(ja, TextToSpeech.QUEUE_FLUSH, p, "r")
  }
  private fun listen() {
    if (!prefs.getBoolean("mic", false) || checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
      return toast(t("Ative o microfone em Ajustes.", "Enable the microphone in Settings."))
    if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(this))
      return toast(t("Este aparelho não tem reconhecimento de voz offline.", "No offline speech recognition on this device."))
    tts.stop(); stt?.destroy()
    stt = SpeechRecognizer.createOnDeviceSpeechRecognizer(this).apply {
      setRecognitionListener(object : Ears() {
        override fun onResults(results: Bundle) { results.heard()?.let { input.setText(it); send() } }
        override fun onPartialResults(p: Bundle?) { p?.heard()?.let { input.setText(it) } }
        override fun onError(error: Int) = toast(t("Não entendi (erro $error). Toque em Falar.", "Didn't catch that (error $error). Tap Speak."))
        override fun onReadyForSpeech(p: Bundle?) = toast(t("Ouvindo…", "Listening…"))
      })
      startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, if (lang == "pt") "pt-BR" else Locale.US.toLanguageTag()))
    }
  }
  private fun pick() {
    if (!prefs.getBoolean("screen", false)) return toast(t("Ative a análise de tela em Ajustes.", "Enable screen analysis in Settings."))
    startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE), 2)
  }
  override fun onActivityResult(code: Int, result: Int, data: Intent?) {
    val uri = data?.data ?: return
    if (code != 2 || result != RESULT_OK) return
    TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).process(InputImage.fromFilePath(this, uri))
      .addOnSuccessListener { screen = it.text; toast(t("Texto lido. Agora faça sua pergunta.", "Text read. Now ask your question.")) }
      .addOnFailureListener { toast("OCR: ${it.message}") }
  }
  override fun onDestroy() { if (current == this) current = null; stt?.destroy(); if (tts.isSpeaking) OverlayService.timer(1500); tts.shutdown(); talking(false); super.onDestroy() }
}
