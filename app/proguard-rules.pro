-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Created by name, by WorkManager and Glance.
-keep class uk.co.aaronburt.rtsp.widget.WidgetRefreshWorker { <init>(android.content.Context, androidx.work.WorkerParameters); }
-keep class uk.co.aaronburt.rtsp.widget.RefreshWidgetAction { <init>(); }
