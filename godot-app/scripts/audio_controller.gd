class_name AudioController
extends Node

var player: AudioStreamPlayer = null
var generator: AudioStreamGenerator = null
var playback: AudioStreamGeneratorPlayback = null

var sample_rate: float = 22050.0
var phase: float = 0.0
var smooth_rpm: float = 4000.0
var smooth_throttle: float = 0.0
var muted: bool = false
var volume: float = 0.8

func _ready() -> void:
    player = AudioStreamPlayer.new()
    generator = AudioStreamGenerator.new()
    generator.mix_rate = sample_rate
    generator.buffer_length = 0.1
    player.stream = generator
    player.bus = "Master"
    add_child(player)
    player.play()
    _update_bus()

    # Give playback a moment to start.
    await get_tree().create_timer(0.15).timeout
    if player.get_stream_playback():
        playback = player.get_stream_playback()

func set_muted(m: bool) -> void:
    muted = m
    _update_bus()

func set_volume(v: float) -> void:
    volume = clampf(v, 0.0, 1.0)
    _update_bus()

func _update_bus() -> void:
    var bus = AudioServer.get_bus_index("Master")
    if bus >= 0:
        AudioServer.set_bus_mute(bus, muted)
        AudioServer.set_bus_volume_db(bus, decibel_to_linear(volume) - 1.0)

func update_engine(rpm: float, throttle: float, delta: float) -> void:
    if not playback:
        if player.get_stream_playback():
            playback = player.get_stream_playback()
        return
    if muted:
        return

    smooth_rpm = lerp(smooth_rpm, rpm, 1.0 - exp(-18.0 * delta))
    smooth_throttle = lerp(smooth_throttle, throttle, 1.0 - exp(-18.0 * delta))

    var frames_available = playback.get_frames_available()
    if frames_available <= 0:
        return

    var base_freq = smooth_rpm / 60.0 * 3.0  # V6 hybrid frequency scaling
    var p_inc = base_freq / sample_rate

    var buffer = PackedVector2Array()
    buffer.resize(frames_available)

    for i in range(frames_available):
        phase = fposmod(phase + p_inc, 1.0)
        var sample = sin(phase * TAU) * 0.5 + sin(phase * TAU * 2.0) * 0.25 + sin(phase * TAU * 3.0) * 0.125
        sample *= (0.2 + 0.8 * smooth_throttle)
        sample = tanh(sample * 1.5)
        buffer[i] = Vector2(sample, sample)

    playback.push_buffer(buffer)

func stop() -> void:
    if player:
        player.stop()
