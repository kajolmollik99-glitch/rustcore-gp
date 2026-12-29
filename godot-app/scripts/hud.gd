class_name HudOverlay
extends Control

var speed_label: Label = nullptr
var gear_label: Label = nullptr
var rpm_bar: ProgressBar = nullptr
var ers_label: Label = nullptr
var delta_label: Label = nullptr
var lap_label: Label = nullptr
var pos_label: Label = nullptr
var start_lights_node: Node2D = nullptr

var btn_throttle: TouchScreenButton = nullptr
var btn_brake: TouchScreenButton = nullptr
var btn_steer_left: TouchScreenButton = nullptr
var btn_steer_right: TouchScreenButton = nullptr
var btn_drs: Button = nullptr
var btn_ers: Button = nullptr
var btn_camera: Button = nullptr

signal throttle_changed(val: float)
signal brake_changed(val: float)
signal steer_changed(val: float)
signal drs_pressed()
signal ers_pressed()
signal camera_pressed()

func _ready() -> void:
    set_anchors_and_offsets_preset(Control.PRESET_FULL_RECT)
    mouse_filter = Control.MOUSE_FILTER_IGNORE
    
    var panel = PanelContainer.new()
    panel.set_anchors_and_offsets_preset(Control.PRESET_TOP_LEFT)
    panel.offset_left = 20
    panel.offset_top = 20
    panel.offset_right = 300
    panel.offset_bottom = 150
    add_child(panel)
    
    var vbox = VBoxContainer.new()
    panel.add_child(vbox)
    
    speed_label = Label.new()
    speed_label.text = "SPEED: 0 KM/H"
    speed_label.add_theme_font_size_override("font_size", 22)
    vbox.add_child(speed_label)
    
    gear_label = Label.new()
    gear_label.text = "GEAR: 1"
    gear_label.add_theme_font_size_override("font_size", 20)
    vbox.add_child(gear_label)
    
    lap_label = Label.new()
    lap_label.text = "LAP: 1 / 5"
    lap_label.add_theme_font_size_override("font_size", 16)
    vbox.add_child(lap_label)
    
    pos_label = Label.new()
    pos_label.text = "POS: P1"
    pos_label.add_theme_font_size_override("font_size", 16)
    vbox.add_child(pos_label)
    
    # Touch buttons container on right / bottom
    var hbox_controls = HBoxContainer.new()
    hbox_controls.set_anchors_and_offsets_preset(Control.PRESET_BOTTOM_RIGHT)
    hbox_controls.offset_right = -40
    hbox_controls.offset_bottom = -40
    add_child(hbox_controls)
    
    btn_drs = Button.new()
    btn_drs.text = "DRS"
    btn_drs.custom_minimum_size = Vector2(100, 60)
    btn_drs.pressed.connect(func(): emit_signal("drs_pressed"))
    hbox_controls.add_child(btn_drs)
    
    btn_ers = Button.new()
    btn_ers.text = "ERS"
    btn_ers.custom_minimum_size = Vector2(100, 60)
    btn_ers.pressed.connect(func(): emit_signal("ers_pressed"))
    hbox_controls.add_child(btn_ers)
    
    btn_camera = Button.new()
    btn_camera.text = "CAM"
    btn_camera.custom_minimum_size = Vector2(100, 60)
    btn_camera.pressed.connect(func(): emit_signal("camera_pressed"))
    hbox_controls.add_child(btn_camera)

func update_hud(snapshot: PackedFloat32Array) -> void:
    if snapshot.size() <= SnapshotLayout.SNAP_SPEED_KMH:
        return
    var speed = snapshot[SnapshotLayout.SNAP_SPEED_KMH]
    var gear = int(snapshot[SnapshotLayout.SNAP_GEAR])
    var lap = int(snapshot[SnapshotLayout.SNAP_LAP])
    var total_laps = int(snapshot[SnapshotLayout.SNAP_TOTAL_LAPS])
    var pos = int(snapshot[SnapshotLayout.SNAP_POSITION])
    
    speed_label.text = "SPEED: %d KM/H" % int(speed)
    gear_label.text = "GEAR: %d" % gear if gear > 0 else "GEAR: R" if gear < 0 else "GEAR: N"
    lap_label.text = "LAP: %d / %d" % [lap, total_laps]
    pos_label.text = "POS: P%d" % pos
