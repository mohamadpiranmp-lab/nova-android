# Keep JavaScript bridge methods exposed to WebView.
-keepclassmembers class com.nova.app.JsBridge {
    @android.webkit.JavascriptInterface <methods>;
}