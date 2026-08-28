# Keep Room entities and org.json intact under R8.
-keep class com.tape.desk.data.db.** { *; }
-dontwarn org.json.**
