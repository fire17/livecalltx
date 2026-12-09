package com.fire17.livecalltx.dialertest

import android.Manifest
import android.app.Activity
import android.app.role.RoleManager
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.TextView

/** "בדיקת חייגן": status, take the role, hand it back, accessibility settings. */
class MainActivity : Activity() {
    private lateinit var status: TextView
    private val refresh: () -> Unit = { if (!isFinishing) status.text = Status.lines(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val (scroll, col) = Ui.column(this)
        Ui.text(this, col, "בדיקת חייגן", 24f, bold = true)
        Ui.text(this, col, "אפליקציית בדיקה נפרדת. שום שמע לא נשמר ולא נשלח; רק מספרים על המסך.", 14f)
        status = Ui.text(this, col, "", 16f)
        Ui.button(this, col, "הפוך לחייגן ברירת המחדל") { requestRole() }
        Ui.button(this, col, "החזר לחייגן של סמסונג") { handBack() }
        Ui.button(this, col, "פתח הגדרות נגישות") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        Ui.button(this, col, "אשר הרשאת מיקרופון") { requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC) }
        Ui.button(this, col, "חייגן") { startActivity(Intent(this, DialActivity::class.java)) }
        Ui.text(this, col, "המדידה מתחילה ממסך השיחה, רק בזמן שיחה פעילה (כפתור \"התחל מדידה\").", 14f)
        setContentView(scroll)
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED &&
            android.os.Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTE)
    }

    override fun onResume() { super.onResume(); CallState.listen(refresh); refresh() }
    override fun onPause() { CallState.unlisten(refresh); super.onPause() }
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) = refresh()
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) = refresh()

    private fun requestRole() {
        val rm = getSystemService(RoleManager::class.java) ?: return
        if (rm.isRoleAvailable(RoleManager.ROLE_DIALER) && !rm.isRoleHeld(RoleManager.ROLE_DIALER)) {
            startActivityForResult(rm.createRequestRoleIntent(RoleManager.ROLE_DIALER), REQ_ROLE)
        }
    }

    /** Hand-back: the system default-apps screen, where he picks the Samsung phone app again. */
    private fun handBack() {
        try { startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) }
        catch (_: Throwable) { startActivity(Intent(Settings.ACTION_SETTINGS)) }
    }

    companion object { private const val REQ_ROLE = 1; private const val REQ_MIC = 2; private const val REQ_NOTE = 3 }
}
