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

    func _get_android_libraries(platform: EditorExportPlatform, debug: bool) -> PackedStringArray:
        if debug:
            return PackedStringArray(["res://addons/rust_core/bin/debug/RustCorePlugin-debug.aar"])
        else:
            return PackedStringArray(["res://addons/rust_core/bin/release/RustCorePlugin-release.aar"])
