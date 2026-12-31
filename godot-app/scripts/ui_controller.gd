class_name UIController
extends CanvasLayer

# UI state
var sim: SimBridge = null
var camera_ctrl: CameraController = null
var main_ref: Node = null

# Race state machine
const STATE_TITLE: int = 0
const STATE_GRID: int = 1
const STATE_RACING: int = 2
const STATE_PAUSED: int = 3
const STATE_SETTINGS: int = 4
const STATE_FINISHED: int = 5

var state: int = STATE_TITLE

# Controls state (driven by multi-touch / mouse)
var steer: float = 0.0
var throttle: float = 0.0
var brake: float = 0.0
var steering_mode: int = 0  # 0 = TOUCH, 1 = TILT
var sound_muted: bool = false
var sound_volume: float = 0.8
var show_debug: bool = false

# UI nodes (created procedurally)
var title_layer: Control = null
var hud_layer: Control = null
var pause_layer: Control = null
var settings_layer: Control = null
var debug_label: Label = null

# Touch tracking
var left_touch_active: bool = false
var right_touch_active: bool = false
var steer_touch_id: int = -1
var throttle_touch_id: int = -1
var brake_touch_id: int = -1
var ers_touch_id: int = -1
var drs_touch_id: int = -1

# Camera mode label
var cam_label: Label = null
# HUD labels
var speed_label: Label = null
var gear_label: Label = null
var lap_label: Label = null
var pos_label: Label = null
var ers_label: Label = null
# Settings controls
var cam_select_btn: Button = null
var steer_mode_btn: Button = null
var mute_btn: Button = null
var volume_slider: HSlider = null
var debug_btn: Button = null

func _ready() -> void:
    set_anchors_and_offsets_preset(Control.PRESET_FULL_RECT)
    # PASS so this layer receives raw multi-touch _input while still letting
    # child buttons/controls receive their own events.
    mouse_filter = Control.MOUSE_FILTER_PASS
    _build_title_ui()
    _build_hud_ui()
    _build_pause_ui()
    _build_settings_ui()
    _build_debug_ui()
    show_title()

func set_sim(s: SimBridge) -> void:
    sim = s

func set_camera(c: CameraController) -> void:
    camera_ctrl = c

func set_main(main: Node) -> void:
    main_ref = main

# ---------------------------------------------------------------------------
# State switching
# ---------------------------------------------------------------------------
func show_title() -> void:
    state = STATE_TITLE
    title_layer.visible = true
    hud_layer.visible = false
    pause_layer.visible = false
    settings_layer.visible = false
    debug_label.visible = false

func show_race() -> void:
    state = STATE_RACING
    title_layer.visible = false
    hud_layer.visible = true
    pause_layer.visible = false
    settings_layer.visible = false
    debug_label.visible = show_debug

func show_pause() -> void:
    state = STATE_PAUSED
    title_layer.visible = false
    hud_layer.visible = false
    pause_layer.visible = true
    settings_layer.visible = false
    debug_label.visible = show_debug

func show_settings() -> void:
    state = STATE_SETTINGS
    title_layer.visible = false
    hud_layer.visible = false
    pause_layer.visible = false
    settings_layer.visible = true
    debug_label.visible = show_debug

func show_finished() -> void:
    state = STATE_FINISHED
    title_layer.visible = false
    hud_layer.visible = false
    pause_layer.visible = false
    settings_layer.visible = false
    debug_label.visible = show_debug

# ---------------------------------------------------------------------------
# Title overlay (translucent live 3D grid behind menu)
# ---------------------------------------------------------------------------
func _build_title_ui() -> void:
    title_layer = Control.new()
    title_layer.set_anchors_and_offsets_preset(Control.PRESET_FULL_RECT)
    title_layer.mouse_filter = Control.MOUSE_FILTER_IGNORE
    add_child(title_layer)

    # Translucent backdrop
    var bg = ColorRect.new()
    bg.color = Color(0.05, 0.06, 0.09, 0.85)
    bg.set_anchors_and_offsets_preset(Control.PRESET_FULL_RECT)
    title_layer.add_child(bg)

    var vbox = VBoxContainer.new()
    vbox.set_anchors_and_offsets_preset(Control.PRESET_CENTER)
    vbox.offset_left = -260
    vbox.offset_top = -180
    vbox.offset_right = 260
    vbox.offset_bottom = 180
    vbox.alignment = BoxContainer.ALIGNMENT_CENTER
    title_layer.add_child(vbox)

    var title_lbl = Label.new()
    title_lbl.text = "RUSTCORE GP"
    title_lbl.add_theme_font_size_override("font_size", 64)
    title_lbl.add_theme_color_override("font_color", Color(1, 1, 1))
    vbox.add_child(title_lbl)

    var subtitle = Label.new()
    subtitle.text = "Godot 4.3  •  Rust Core  •  Android"
    subtitle.add_theme_font_size_override("font_size", 18)
    subtitle.add_theme_color_override("font_color", Color(0.7, 0.7, 0.8))
    vbox.add_child(subtitle)

    var btn_race = Button.new()
    btn_race.text = "RACE"
    btn_race.custom_minimum_size = Vector2(240, 56)
    btn_race.pressed.connect(func(): _on_race_pressed())
    vbox.add_child(btn_race)

    var btn_settings = Button.new()
    btn_settings.text = "SETTINGS"
    btn_settings.custom_minimum_size = Vector2(240, 56)
    btn_settings.pressed.connect(func(): show_settings())
    vbox.add_child(btn_settings)

    # Camera snapshot hint
    var hint = Label.new()
    hint.text = "Grid cam snaps to start/finish gantry"
    hint.add_theme_font_size_override("font_size", 14)
    hint.add_theme_color_override("font_color", Color(0.5, 0.5, 0.6))
    vbox.add_child(hint)

# ---------------------------------------------------------------------------
# Racing HUD
# ---------------------------------------------------------------------------
func _build_hud_ui() -> void:
    hud_layer = Control.new()
    hud_layer.set_anchors_and_offsets_preset(Control.PRESET_FULL_RECT)
    hud_layer.mouse_filter = Control.MOUSE_FILTER_IGNORE
    add_child(hud_layer)

    # Left-bottom HUD panel
    var panel = PanelContainer.new()
    panel.set_anchors_and_offsets_preset(Control.PRESET_BOTTOM_LEFT)
    panel.offset_left = 16
    panel.offset_bottom = 16
    panel.offset_right = 320
    panel.offset_bottom = 16
    panel.offset_top = 220
    hud_layer.add_child(panel)

    var vbox = VBoxContainer.new()
    vbox.offset_left = 12
    vbox.offset_top = 12
    vbox.offset_right = 12
    vbox.offset_bottom = 12
    panel.add_child(vbox)

    speed_label = Label.new()
    speed_label.text = "0 KM/H"
    speed_label.add_theme_font_size_override("font_size", 30)
    speed_label.add_theme_color_override("font_color", Color(1, 1, 1))
    vbox.add_child(speed_label)

    gear_label = Label.new()
    gear_label.text = "GEAR: 1"
    gear_label.add_theme_font_size_override("font_size", 22)
    gear_label.add_theme_color_override("font_color", Color(0.9, 0.9, 1.0))
    vbox.add_child(gear_label)

    lap_label = Label.new()
    lap_label.text = "LAP: 1 / 5"
    lap_label.add_theme_font_size_override("font_size", 18)
    lap_label.add_theme_color_override("font_color", Color(0.85, 0.85, 0.9))
    vbox.add_child(lap_label)

    pos_label = Label.new()
    pos_label.text = "P10"
    pos_label.add_theme_font_size_override("font_size", 18)
    pos_label.add_theme_color_override("font_color", Color(0.85, 0.85, 0.9))
    vbox.add_child(pos_label)

    ers_label = Label.new()
    ers_label.text = "ERS: 82%"
    ers_label.add_theme_font_size_override("font_size", 16)
    ers_label.add_theme_color_override("font_color", Color(0.6, 0.8, 1.0))
    vbox.add_child(ers_label)

    # Right side: CAM + PAUSE buttons
    var right_vbox = VBoxContainer.new()
    right_vbox.set_anchors_and_offsets_preset(Control.PRESET_TOP_RIGHT)
    right_vbox.offset_right = 16
    right_vbox.offset_top = 16
    right_vbox.offset_left = 300
    right_vbox.offset_bottom = 300
    right_vbox.alignment = BoxContainer.ALIGNMENT_END
    hud_layer.add_child(right_vbox)

    cam_label = Label.new()
    cam_label.text = "CAM: CHASE"
    cam_label.add_theme_font_size_override("font_size", 18)
    cam_label.add_theme_color_override("font_color", Color(1, 1, 1))
    right_vbox.add_child(cam_label)

    var btn_cam = Button.new()
    btn_cam.text = "CAM"
    btn_cam.custom_minimum_size = Vector2(96, 44)
    btn_cam.pressed.connect(func(): _on_cam_pressed())
    right_vbox.add_child(btn_cam)

    var btn_pause = Button.new()
    btn_pause.text = "PAUSE"
    btn_pause.custom_minimum_size = Vector2(96, 44)
    btn_pause.pressed.connect(func(): _on_pause_pressed())
    right_vbox.add_child(btn_pause)

    # Bottom-right touch controls (drawn as touch zones, no visible buttons to keep clean)
    _build_touch_zones(hud_layer)

# ---------------------------------------------------------------------------
# Pause overlay
# ---------------------------------------------------------------------------
func _build_pause_ui() -> void:
    pause_layer = Control.new()
    pause_layer.set_anchors_and_offsets_preset(Control.PRESET_FULL_RECT)
    pause_layer.mouse_filter = Control.MOUSE_FILTER_STOP
    pause_layer.visible = false
    add_child(pause_layer)

    var bg = ColorRect.new()
    bg.color = Color(0.1, 0.1, 0.12, 0.8)
    bg.set_anchors_and_offsets_preset(Control.PRESET_FULL_RECT)
    pause_layer.add_child(bg)

    var vbox = VBoxContainer.new()
    vbox.set_anchors_and_offsets_preset(Control.PRESET_CENTER)
    vbox.offset_left = -200
    vbox.offset_top = -160
    vbox.offset_right = 200
    vbox.offset_bottom = 160
    vbox.alignment = BoxContainer.ALIGNMENT_CENTER
    pause_layer.add_child(vbox)

    var lbl = Label.new()
    lbl.text = "PAUSED"
    lbl.add_theme_font_size_override("font_size", 48)
    lbl.add_theme_color_override("font_color", Color(1, 1, 1))
    vbox.add_child(lbl)

    var btn_resume = Button.new()
    btn_resume.text = "RESUME"
    btn_resume.custom_minimum_size = Vector2(220, 52)
    btn_resume.pressed.connect(func(): show_race())
    vbox.add_child(btn_resume)

    var btn_restart = Button.new()
    btn_restart.text = "RESTART"
    btn_restart.custom_minimum_size = Vector2(220, 52)
    btn_restart.pressed.connect(func(): _on_restart_pressed())
    vbox.add_child(btn_restart)

    var btn_settings_pause = Button.new()
    btn_settings_pause.text = "SETTINGS"
    btn_settings_pause.custom_minimum_size = Vector2(220, 52)
    btn_settings_pause.pressed.connect(func(): show_settings())
    vbox.add_child(btn_settings_pause)

    var btn_title = Button.new()
    btn_title.text = "TITLE"
    btn_title.custom_minimum_size = Vector2(220, 52)
    btn_title.pressed.connect(func(): show_title())
    vbox.add_child(btn_title)

# ---------------------------------------------------------------------------
# Settings overlay
# ---------------------------------------------------------------------------
func _build_settings_ui() -> void:
    settings_layer = Control.new()
    settings_layer.set_anchors_and_offsets_preset(Control.PRESET_FULL_RECT)
    settings_layer.mouse_filter = Control.MOUSE_FILTER_STOP
    settings_layer.visible = false
    add_child(settings_layer)

    var bg = ColorRect.new()
    bg.color = Color(0.1, 0.1, 0.12, 0.85)
    bg.set_anchors_and_offsets_preset(Control.PRESET_FULL_RECT)
    settings_layer.add_child(bg)

    var scroll = ScrollContainer.new()
    scroll.set_anchors_and_offsets_preset(Control.PRESET_CENTER)
    scroll.offset_left = -320
    scroll.offset_top = -240
    scroll.offset_right = 320
    scroll.offset_bottom = 240
    settings_layer.add_child(scroll)

    var vbox = VBoxContainer.new()
    vbox.alignment = BoxContainer.ALIGNMENT_CENTER
    scroll.add_child(vbox)

    var lbl = Label.new()
    lbl.text = "SETTINGS"
    lbl.add_theme_font_size_override("font_size", 40)
    lbl.add_theme_color_override("font_color", Color(1, 1, 1))
    vbox.add_child(lbl)

    # Camera selector
    var cam_hbox = HBoxContainer.new()
    cam_hbox.alignment = BoxContainer.ALIGNMENT_CENTER
    var cam_lbl = Label.new()
    cam_lbl.text = "Camera:"
    cam_lbl.add_theme_font_size_override("font_size", 20)
    cam_hbox.add_child(cam_lbl)
    cam_select_btn = Button.new()
    cam_select_btn.text = "CHASE"
    cam_select_btn.custom_minimum_size = Vector2(140, 40)
    cam_select_btn.pressed.connect(func(): _cycle_cam_setting())
    cam_hbox.add_child(cam_select_btn)
    vbox.add_child(cam_hbox)

    # Steering mode
    var steer_hbox = HBoxContainer.new()
    steer_hbox.alignment = BoxContainer.ALIGNMENT_CENTER
    var steer_lbl = Label.new()
    steer_lbl.text = "Steering:"
    steer_lbl.add_theme_font_size_override("font_size", 20)
    steer_hbox.add_child(steer_lbl)
    steer_mode_btn = Button.new()
    steer_mode_btn.text = "TOUCH"
    steer_mode_btn.custom_minimum_size = Vector2(140, 40)
    steer_mode_btn.pressed.connect(func(): _cycle_steer_mode())
    steer_hbox.add_child(steer_mode_btn)
    vbox.add_child(steer_hbox)

    # Mute toggle
    var mute_hbox = HBoxContainer.new()
    mute_hbox.alignment = BoxContainer.ALIGNMENT_CENTER
    var mute_lbl = Label.new()
    mute_lbl.text = "Sound:"
    mute_lbl.add_theme_font_size_override("font_size", 20)
    mute_hbox.add_child(mute_lbl)
    mute_btn = Button.new()
    mute_btn.text = "MUTE"
    mute_btn.custom_minimum_size = Vector2(140, 40)
    mute_btn.pressed.connect(func(): _toggle_mute())
    mute_hbox.add_child(mute_btn)
    vbox.add_child(mute_hbox)

    # Volume slider
    var vol_hbox = HBoxContainer.new()
    vol_hbox.alignment = BoxContainer.ALIGNMENT_CENTER
    var vol_lbl = Label.new()
    vol_lbl.text = "Volume:"
    vol_lbl.add_theme_font_size_override("font_size", 20)
    vol_hbox.add_child(vol_lbl)
    volume_slider = HSlider.new()
    volume_slider.min = 0
    volume_slider.max = 100
    volume_slider.value = int(sound_volume * 100)
    volume_slider.custom_minimum_size = Vector2(200, 24)
    volume_slider.value_changed.connect(func(v): _on_volume_changed(v))
    vol_hbox.add_child(volume_slider)
    vbox.add_child(vol_hbox)

    # Debug toggle
    var dbg_hbox = HBoxContainer.new()
    dbg_hbox.alignment = BoxContainer.ALIGNMENT_CENTER
    var dbg_lbl = Label.new()
    dbg_lbl.text = "Show Debug:"
    dbg_lbl.add_theme_font_size_override("font_size", 20)
    dbg_hbox.add_child(dbg_lbl)
    debug_btn = Button.new()
    debug_btn.text = "OFF"
    debug_btn.custom_minimum_size = Vector2(140, 40)
    debug_btn.pressed.connect(func(): _toggle_debug())
    dbg_hbox.add_child(debug_btn)
    vbox.add_child(dbg_hbox)

    var btn_close = Button.new()
    btn_close.text = "CLOSE"
    btn_close.custom_minimum_size = Vector2(220, 52)
    btn_close.pressed.connect(func(): _on_settings_close())
    vbox.add_child(btn_close)

# ---------------------------------------------------------------------------
# Debug overlay
# ---------------------------------------------------------------------------
func _build_debug_ui() -> void:
    debug_label = Label.new()
    debug_label.set_anchors_and_offsets_preset(Control.PRESET_TOP_LEFT)
    debug_label.offset_left = 12
    debug_label.offset_top = 12
    debug_label.add_theme_font_size_override("font_size", 14)
    debug_label.add_theme_color_override("font_color", Color(0.0, 1, 0))
    debug_label.visible = False
    add_child(debug_label)

# ---------------------------------------------------------------------------
# Touch controls
# ---------------------------------------------------------------------------
func _build_touch_zones(root: Control) -> void:
    # Bottom-left steer zone (invisible, handled in _input by index)
    var steer_zone = Control.new()
    steer_zone.set_anchors_and_offsets_preset(Control.PRESET_BOTTOM_LEFT)
    steer_zone.offset_left = 0
    steer_zone.offset_bottom = 0
    steer_zone.offset_right = 400
    steer_zone.offset_top = 400
    steer_zone.mouse_filter = Control.MOUSE_FILTER_IGNORE
    root.add_child(steer_zone)

    # Bottom-right throttle/brake/ERS/DRS zone
    var act_zone = Control.new()
    act_zone.set_anchors_and_offsets_preset(Control.PRESET_BOTTOM_RIGHT)
    act_zone.offset_right = 0
    act_zone.offset_bottom = 0
    act_zone.offset_left = 520
    act_zone.offset_top = 300
    act_zone.mouse_filter = Control.MOUSE_FILTER_IGNORE
    root.add_child(act_zone)

# ---------------------------------------------------------------------------
# Input handling (multi-touch by event.index + mouse fallback)
# ---------------------------------------------------------------------------
func _input(event: InputEvent) -> void:
    if state == STATE_TITLE or state == STATE_SETTINGS or state == STATE_PAUSED:
        return  # UI buttons handle their own input

    if event is InputEventScreenTouch:
        var idx = event.index
        var x = event.position.x
        var y = event.position.y
        var pressed = event.pressed
        var screen_w = get_viewport_rect().size.x
        var screen_h = get_viewport_rect().size.y
        var mid_x = screen_w * 0.5

        if event.button_index == MOUSE_BUTTON_LEFT:
            if x < mid_x:
                # Left side: steer
                if pressed:
                    steer_touch_id = idx
                    left_touch_active = True
                else:
                    if steer_touch_id == idx:
                        steer_touch_id = -1
                        left_touch_active = False
                _update_steer_from_touch(x, screen_w)
            else:
                # Right side: brake / throttle / ERS / DRS
                if y > screen_h * 0.55:
                    # lower right: throttle
                    if pressed:
                        throttle_touch_id = idx
                    else:
                        if throttle_touch_id == idx:
                            throttle_touch_id = -1
                    _update_throttle_from_touch(y, screen_h, pressed)
                else:
                    # upper right: brake / ERS / DRS zones by x
                    if pressed:
                        brake_touch_id = idx
                    else:
                        if brake_touch_id == idx:
                            brake_touch_id = -1
                    _update_brake_from_touch(y, screen_h, pressed)

    elif event is InputEventScreenDrag:
        var idx = event.index
        var x = event.position.x
        var screen_w = get_viewport_rect().size.x
        var mid_x = screen_w * 0.5
        if x < mid_x and steer_touch_id == idx:
            _update_steer_from_touch(x, screen_w)

    elif event is InputEventMouseButton and steering_mode == 0:
        # Mouse fallback for desktop testing
        var x = event.position.x
        var screen_w = get_viewport_rect().size.x
        if event.button_index == MOUSE_BUTTON_LEFT:
            if x < screen_w * 0.5:
                if event.pressed:
                    steer_touch_id = 0
                else:
                    steer_touch_id = -1
                    steer = 0.0
                _update_steer_from_touch(x, screen_w)

    elif event is InputEventMouseMotion and steering_mode == 0:
        var x = event.position.x
        var screen_w = get_viewport_rect().size.x
        if steer_touch_id == 0:
            _update_steer_from_touch(x, screen_w)

    # Tilt steering (accelerometer)
    if steering_mode == 1:
        var accel = Input.get_accelerometer()
        # deadzone + clamp
        if absf(accel.x) > 0.15:
            steer = clampf(accel.x * 1.6, -1.0, 1.0)
        else:
            steer = 0.0

func _update_steer_from_touch(x: float, screen_w: float) -> void:
    var mid_x = screen_w * 0.5
    var rel = (x - mid_x * 0.5) / (mid_x * 0.5)  # -1 .. 1 over left half
    steer = clampf(rel * 1.4, -1.0, 1.0)

func _update_throttle_from_touch(y: float, screen_h: float, pressed: bool) -> void:
    if pressed:
        throttle = clampf((screen_h - y) / (screen_h * 0.45), 0.0, 1.0)
    else:
        throttle = 0.0

func _update_brake_from_touch(y: float, screen_h: float, pressed: bool) -> void:
    if pressed:
        brake = clampf((screen_h - y) / (screen_h * 0.45), 0.0, 1.0)
    else:
        brake = 0.0

# ---------------------------------------------------------------------------
# Button actions
# ---------------------------------------------------------------------------
func _on_race_pressed() -> void:
    if sim:
        sim.start_weekend(3, 0, 0)  # Grand Prix, circuit 0, 5 laps
    show_race()

func _on_cam_pressed() -> void:
    if camera_ctrl:
        camera_ctrl.cycle_camera()
        _update_cam_label()

func _on_pause_pressed() -> void:
    show_pause()

func _on_restart_pressed() -> void:
    if sim:
        sim.reset_car()
    show_race()

func _on_settings_close() -> void:
    if state == STATE_PAUSED:
        show_pause()
    else:
        show_title()

func _cycle_cam_setting() -> void:
    if not camera_ctrl:
        return
    camera_ctrl.cycle_camera()
    _update_cam_label()

func _cycle_steer_mode() -> void:
    steering_mode = (steering_mode + 1) % 2
    steer_mode_btn.text = "TOUCH" if steering_mode == 0 else "TILT"

func _toggle_mute() -> void:
    sound_muted = not sound_muted
    mute_btn.text = "UNMUTE" if sound_muted else "MUTE"
    # Apply to audio bus via main if available
    if main_ref and main_ref.has_method("set_audio_muted"):
        main_ref.set_audio_muted(sound_muted)

func _on_volume_changed(v: float) -> void:
    sound_volume = v / 100.0
    if main_ref and main_ref.has_method("set_audio_volume"):
        main_ref.set_audio_volume(sound_volume)

func _toggle_debug() -> void:
    show_debug = not show_debug
    debug_btn.text = "ON" if show_debug else "OFF"
    debug_label.visible = show_debug
    if state == STATE_RACING or state == STATE_PAUSED:
        debug_label.visible = show_debug

func _update_cam_label() -> void:
    if not camera_ctrl:
        return
    var name = "CHASE"
    match camera_ctrl.mode:
        CameraController.CamMode.CHASE: name = "CHASE"
        CameraController.CamMode.T_CAM: name = "T-CAM"
        CameraController.CamMode.HELMET: name = "HELMET"
    cam_label.text = "CAM: " + name

# ---------------------------------------------------------------------------
# HUD update from snapshot
# ---------------------------------------------------------------------------
func update_hud(snapshot: PackedFloat32Array) -> void:
    if snapshot.size() <= SnapshotLayout.SNAP_SPEED_KMH:
        return
    var speed = int(snapshot[SnapshotLayout.SNAP_SPEED_KMH])
    var gear = int(snapshot[SnapshotLayout.SNAP_GEAR])
    var lap = int(snapshot[SnapshotLayout.SNAP_LAP])
    var total = int(snapshot[SnapshotLayout.SNAP_TOTAL_LAPS])
    var pos = int(snapshot[SnapshotLayout.SNAP_POSITION])
    var ers = int(snapshot[SnapshotLayout.SNAP_ERS_PCT])

    speed_label.text = str(speed) + " KM/H"
    gear_label.text = "GEAR: " + str(gear) if gear > 0 else ("GEAR: R" if gear < 0 else "GEAR: N")
    lap_label.text = "LAP: " + str(lap) + " / " + str(total)
    pos_label.text = "P" + str(pos)
    ers_label.text = "ERS: " + str(ers) + "%"

    # Start/grid lights
    var lights = int(snapshot[SnapshotLayout.SNAP_START_LIGHTS])
    var phase = int(snapshot[SnapshotLayout.SNAP_RACE_PHASE])
    if phase == SnapshotLayout.PHASE_GRID:
        gear_label.text = "LIGHTS: " + str(lights) + "  GEAR: " + str(gear)

# ---------------------------------------------------------------------------
# Debug text
# ---------------------------------------------------------------------------
func update_debug(snapshot: PackedFloat32Array, delta: float, fps: float) -> void:
    if not show_debug:
        return
    var lines = []
    if sim:
        lines.append("PLUGIN: " + sim.get_plugin_name() + " (" + ("bound" if sim.is_plugin_available() else "MOCK") + ")")
        var err = sim.get_last_error()
        if err != "":
            lines.append("ERR: " + err)
    lines.append("TICK: " + str(delta))
    if snapshot.size() > SnapshotLayout.SNAP_PLAYER_X:
        lines.append("SNAP: " + str(snapshot.size()))
        lines.append("XYZ: %.2f %.2f %.2f" % [snapshot[SnapshotLayout.SNAP_PLAYER_X], snapshot[SnapshotLayout.SNAP_PLAYER_Y], snapshot[SnapshotLayout.SNAP_ELEVATION]])
        lines.append("YAW: %.2f" % snapshot[SnapshotLayout.SNAP_HEADING])
    lines.append("FPS: %.1f" % fps)
    debug_label.text = lines.join("\n")

# ---------------------------------------------------------------------------
# Expose current controls for main.gd / sim
# ---------------------------------------------------------------------------
func get_controls() -> Vector3:
    return Vector3(steer, throttle, brake)
