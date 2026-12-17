# Сжатие release-сборки (R8). Наш код НЕ переименовываем: Gson разбирает ответы ABCP/Laximo/сервера
# по именам полей data-классов, а ленты/кэши сохраняются тем же Gson. Сжимаются библиотеки.
-keep class com.example.myapplication.** { *; }
-keepattributes Signature, InnerClasses, EnclosingMethod, *Annotation*, SourceFile, LineNumberTable

# Gson: TypeToken с дженериками (списки в ленте уведомлений, кэши)
-keep class com.google.gson.reflect.TypeToken { *; }
-keep class * extends com.google.gson.reflect.TypeToken

# Retrofit + корутины: интерфейсы API и Response с дженериками
-keep,allowobfuscation,allowshrinking interface retrofit2.Call
-keep,allowobfuscation,allowshrinking class retrofit2.Response
-keep,allowobfuscation,allowshrinking class kotlin.coroutines.Continuation

# Отчёты о сбоях в AppMetrica — с номерами строк, но без путей исходников
-renamesourcefileattribute SourceFile

# SDK, которые создают классы по имени (отражение, JNI, манифест). Без этих правил
# 1.0.60 падала на телефоне после включения R8 — сжимаем только то, что точно не используется.
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.** { *; }
-dontwarn com.google.mlkit.**
-dontwarn com.google.android.gms.**

-keep class com.google.firebase.** { *; }
-dontwarn com.google.firebase.**

-keep class ru.rustore.** { *; }
-dontwarn ru.rustore.**

-keep class io.appmetrica.** { *; }
-dontwarn io.appmetrica.**

-keep class coil.** { *; }
-keep class androidx.work.** { *; }
