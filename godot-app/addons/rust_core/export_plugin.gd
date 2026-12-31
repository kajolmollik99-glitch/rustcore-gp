@tool
extends EditorPlugin

var export_plugin = RustCoreExportPlugin.new()

func _enter_tree() -> void:
    add_export_plugin(export_plugin)

func _exit_tree() -> void:
    remove_export_plugin(export_plugin)

class RustCoreExportPlugin extends EditorExportPlugin:
    func _get_plugin_name() -> String:
        return "RustCorePlugin"

    # Return the plugin AAR that Godot's Android gradle build will merge into the APK.
    # The AAR (built by godot-plugin/ and copied to android/plugins/rust_core.aar)
    # bundles librust_core.so in jni/arm64-v8a/.
    func _get_android_libraries(platform: EditorExportPlatform, debug: bool) -> PackedStringArray:
        return PackedStringArray(["res://android/plugins/rust_core.aar"])
