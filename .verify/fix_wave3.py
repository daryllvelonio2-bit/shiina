import pathlib

def patch(path, old, new):
    p = pathlib.Path(path)
    t = p.read_text()
    if old not in t:
        print("MISS " + path + ": " + old[:60])
        return
    p.write_text(t.replace(old, new, 1))
    print("OK   " + path)

FL = "app/src/main/java/com/example/shiina/files/FileLibraryScreen.kt"
patch(FL,
      "produceState<List<File>>(emptyList(), refreshTick)",
      "produceState<List<LibraryFile>>(emptyList(), refreshTick)")
patch(FL,
      "val scope = androidx.compose.runtime.rememberCoroutineScope()",
      "val scope = androidx.compose.runtime.rememberCoroutineScope()")

p = pat

[tool argument clipped when replayed: middle omitted]

""")


p = patch("app/src/main/java/com/example/shiina/backup/BackupEngine.kt",
      "import android.os.Base64", "import android.util.Base64")
