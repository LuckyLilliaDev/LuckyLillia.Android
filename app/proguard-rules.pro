# Keep Android components and service contracts intact under R8
-keep class io.luckylillia.android.LuckyLilliaApp { *; }
-keep class io.luckylillia.android.MainActivity { *; }
-keep class io.luckylillia.android.service.BotForegroundService { *; }
-keep class io.luckylillia.android.service.BootReceiver { *; }
-keep class io.luckylillia.android.runtime.BundleManifest { *; }
