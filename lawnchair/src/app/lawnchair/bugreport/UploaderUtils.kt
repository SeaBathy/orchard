package app.lawnchair.bugreport

/**
 * Uploads a crash report to katb.in (a public paste site) and returns its link, so the user can
 * share the link instead of a file.
 *
 * Strictly user-initiated: the only caller is [UploaderService], which is only started by the
 * "Upload" action of a crash notification ([BugReportReceiver], not exported). Crash reports are
 * otherwise only saved in the app's cache folder; nothing is ever sent automatically.
 */
object UploaderUtils {

    // Lazy: building the client is cheap and makes no request, but there is no reason to do it
    // before the user actually taps "Upload".
    private val katbinService by lazy { KatbinService.create() }

    /** Shows the "Upload" action in crash notifications. */
    const val IS_ALIVE_AVAILABLE = true

    suspend fun upload(report: BugReport): String {
        val body = KatbinUploadBody(KatbinPaste(content = report.contents))
        val result = katbinService.upload(body)
        return "https://katb.in/${result.id}"
    }
}
