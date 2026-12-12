package com.oguripet
import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.pm.PackageManager
import android.os.*
import android.speech.*
import android.graphics.PixelFormat
import android.provider.Settings
import android.view.*
import android.widget.ImageView
import android.widget.TextView
import android.graphics.Color
import android.graphics.drawable.GradientDrawable

class OverlayService : Service() {
  companion object {
    var pet: ImageView? = null
    private var instance: OverlayService? = null
    private var chatOpen = false
    fun say(text: String) { instance?.showBubble(text) }
    fun timer(ms: Long) { instance?.handler?.post { instance?.expire(ms) } }
    fun refresh() { instance?.update() }
    fun chat(open: Boolean) { chatOpen = open; instance?.listen() }
  }
  private var ear: SpeechRecognizer? = null
  private val handler = Handler(Looper.getMainLooper())
  private val again = Runnable { listen() }
  private var micAllowed = false
  override fun onBind(i: Intent?) = null
  override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
    instance = this
    val nm = getSystemService(NotificationManager::class.java)
    nm.createNotificationChannel(NotificationChannel("pet", "OguriPet", NotificationManager.IMPORTANCE_LOW))
    val stop = PendingIntent.getService(this, 1, Intent(this, OverlayService::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
    val n = Notification.Builder(this, "pet").setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle("OguriPet")
      .addAction(Notification.Action.Builder(null, t("Fechar", "Close"), stop).build()).build()
    val base = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
    micAllowed = prefs.getBoolean("wake", false) && checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    // Android refuses a microphone service restarted from the background.
    if (micAllowed) micAllowed = runCatching { startForeground(1, n, base or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) }.isSuccess
    if (!micAllowed) { if (base != 0) startForeground(1, n, base) else startForeground(1, n) }
    if (i?.action == "stop" || !Settings.canDrawOverlays(this)) { stopSelf(); return START_NOT_STICKY }
    if (pet == null) show()
    listen()
    return START_STICKY
  }
  private fun show() {
    val wm = getSystemService(WindowManager::class.java)
    val size = size()
    val lp = WindowManager.LayoutParams(size, size, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
      WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT)
    lp.gravity = Gravity.TOP or Gravity.START; lp.x = 40; lp.y = 300
    val v = ImageView(this).apply { chibi(false) }
    val taps = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
      override fun onDoubleTap(e: MotionEvent): Boolean {
        open(false); return true
      }
    })
    var dx = 0f; var dy = 0f
    v.setOnTouchListener { _, e ->
      taps.onTouchEvent(e)
      if (e.action == MotionEvent.ACTION_DOWN) { dx = lp.x - e.rawX; dy = lp.y - e.rawY }
      if (e.action == MotionEvent.ACTION_MOVE) { lp.x = (dx + e.rawX).toInt(); lp.y = (dy + e.rawY).toInt(); wm.updateViewLayout(v, lp); follow() }
      true
    }
    wm.addView(v, lp); pet = v; place = lp
  }
  private var place: WindowManager.LayoutParams? = null
  private var bubble: TextView? = null
  private val hide = Runnable { hideBubble() }
  private fun size() = (prefs.getInt("size", 130) * resources.displayMetrics.density).toInt()
  private fun update() {
    val v = pet ?: return; val lp = place ?: return
    hideBubble(); v.chibi(false); lp.width = size(); lp.height = size()
    getSystemService(WindowManager::class.java).updateViewLayout(v, lp)
  }
  private fun showBubble(s: String) {
    if (pet == null) return
    hideBubble()
    val d = resources.displayMetrics.density
    val v = TextView(this).apply {
      text = if (s.length > 220) s.take(220) + "…" else s
      textSize = 14f; setTextColor(Color.BLACK); maxWidth = (240 * d).toInt()
      setPadding((12 * d).toInt(), (8 * d).toInt(), (12 * d).toInt(), (8 * d).toInt())
      background = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = 16 * d }
    }
    val lp = WindowManager.LayoutParams(-2, -2, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
      WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE, PixelFormat.TRANSLUCENT)
    lp.gravity = Gravity.TOP or Gravity.START
    lp.alpha = 0.8f // Android 12+ blocks touches under more opaque pass-through overlays.
    getSystemService(WindowManager::class.java).addView(v, lp); bubble = v
    v.post { follow() }
    expire(4000L + 70L * s.length)
  }
  private fun follow() {
    val v = bubble ?: return; val at = place ?: return
    val lp = v.layoutParams as WindowManager.LayoutParams
    lp.x = (at.x + at.width / 2 - v.width / 2).coerceIn(0, maxOf(0, resources.displayMetrics.widthPixels - v.width))
    lp.y = maxOf(0, at.y - v.height)
    getSystemService(WindowManager::class.java).updateViewLayout(v, lp)
  }
  private fun expire(ms: Long) { handler.removeCallbacks(hide); if (ms > 0) handler.postDelayed(hide, ms) }
  private fun hideBubble() {
    handler.removeCallbacks(hide)
    bubble?.let { getSystemService(WindowManager::class.java).removeView(it) }; bubble = null
  }
  private fun open(listen: Boolean) = startActivity(Intent(this, ChatActivity::class.java)
    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("listen", listen))
  fun listen() {
    handler.removeCallbacks(again); ear?.destroy(); ear = null
    if (!micAllowed || !prefs.getBoolean("wake", false) || chatOpen || pet == null) return
    if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(this)) return
    ear = SpeechRecognizer.createOnDeviceSpeechRecognizer(this).apply {
      setRecognitionListener(object : Ears() {
        override fun onResults(results: Bundle) {
          val said = results.heard().orEmpty().lowercase().replace(" ", "")
          val call = if (charId.isEmpty()) "oguri" else charName.lowercase().substringBefore(' ')
          if (call in said || (charId.isEmpty() && "ogury" in said)) open(true)
          handler.postDelayed(again, 1500)
        }
        override fun onError(error: Int) { handler.postDelayed(again, 1500) }
      })
      startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, if (lang == "pt") "pt-BR" else "en-US"))
    }
  }
  override fun onDestroy() {
    hideBubble(); handler.removeCallbacks(again); ear?.destroy(); ear = null; instance = null
    pet?.let { getSystemService(WindowManager::class.java).removeView(it) }; pet = null
  }
}
