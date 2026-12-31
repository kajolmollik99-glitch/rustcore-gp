class_name SnapshotLayout
extends RefCounted

# Exact mirror of rust-core/src/game.rs snapshot layout.
# Snapshot is a flat 618-float array:
#   [0..127]    header
#   [128..607]  20 cars x 24 floats
#   [608..617]  10 extra floats
const NUM_TEAMS: int = 10
const NUM_CARS: int = 20
const CAR_STRIDE: int = 24
const SNAPSHOT_HEADER: int = 128
const EXTRA_LEN: int = 10
const EXTRA_BASE: int = 608 # SNAPSHOT_HEADER + NUM_CARS * CAR_STRIDE
const SNAPSHOT_LEN: int = 618 # EXTRA_BASE + EXTRA_LEN

# Session modes (legacy start_session / start_weekend)
const MODE_TIME_TRIAL: int = 0
const MODE_PRACTICE: int = 1
const MODE_QUALIFYING: int = 2
const MODE_GRAND_PRIX: int = 3

# Race phase values from rust-core
const PHASE_TIME_TRIAL: int = 0
const PHASE_GRID: int = 1
const PHASE_RACING: int = 2
const PHASE_FINISHED: int = 3

const DISTANCE_5_LAPS: int = 0
const DISTANCE_25: int = 1
const DISTANCE_50: int = 2
const DISTANCE_100: int = 3

# Header indices
const SNAP_PLAYER_X: int = 0
const SNAP_PLAYER_Y: int = 1
const SNAP_HEADING: int = 2
const SNAP_SPEED_KMH: int = 3
const SNAP_GEAR: int = 4
const SNAP_RPM: int = 5
const SNAP_ERS_PCT: int = 6
const SNAP_ERS_MODE: int = 7
const SNAP_DRS_STATE: int = 8
const SNAP_COMPOUND: int = 9
const SNAP_TYRE_WEAR: int = 10
const SNAP_TYRE_TEMP: int = 11
const SNAP_LAP: int = 12
const SNAP_TOTAL_LAPS: int = 13
const SNAP_LAP_TIME: int = 14
const SNAP_SECTOR1: int = 15
const SNAP_SECTOR2: int = 16
const SNAP_SECTOR3: int = 17
const SNAP_DELTA: int = 18
const SNAP_DELTA_FLAG: int = 19
const SNAP_POSITION: int = 20
const SNAP_TOTAL_CARS: int = 21
const SNAP_START_LIGHTS: int = 22
const SNAP_RACE_PHASE: int = 23
const SNAP_SURFACE: int = 24
const SNAP_VIBRATION: int = 25
const SNAP_WHEEL_LOCK: int = 26
const SNAP_THROTTLE: int = 27
const SNAP_BRAKE: int = 28
const SNAP_STEER: int = 29
const SNAP_GAP_AHEAD: int = 30
const SNAP_BEST_LAP: int = 31
const SNAP_LAST_LAP: int = 32
const SNAP_DRS_ELIGIBLE: int = 33
const SNAP_ERS_DEPLOYED_PCT: int = 34
const SNAP_SESSION_MODE: int = 35
const SNAP_RACE_TIME: int = 36
const SNAP_DRS_ARMED: int = 37
const SNAP_LAP_RUNNING: int = 38
const SNAP_RACE_FINISHED: int = 39
const SNAP_LAT_OFFSET: int = 40
const SNAP_DRS_ZONE: int = 41
const SNAP_LAP_VALID: int = 42
const SNAP_ERS_DEPLOYING: int = 43
const SNAP_TOTAL_DISTANCE: int = 44
const SNAP_PLAYER_LAPS: int = 45
const SNAP_AUTO_GEARBOX: int = 46
const SNAP_REV_LIMITER: int = 47
const SNAP_ELEVATION: int = 48
const SNAP_BANKING: int = 49
const SNAP_TYRE_CORE_TEMP: int = 50
const SNAP_TYRE_GRAINING: int = 51
const SNAP_TYRE_BLISTERING: int = 52
const SNAP_FLAT_SPOT: int = 53
const SNAP_WEATHER_RAIN: int = 54
const SNAP_TRACK_WETNESS: int = 55
const SNAP_STANDING_WATER: int = 56
const SNAP_RUBBER: int = 57
const SNAP_FLAG_STATE: int = 58
const SNAP_FLAG_TIMER: int = 59
const SNAP_VSC_TARGET: int = 60
const SNAP_SC_ACTIVE: int = 61
const SNAP_SC_S: int = 62
const SNAP_SC_LAT: int = 63
const SNAP_PIT_STATE: int = 64
const SNAP_PIT_TIMER: int = 65
const SNAP_PIT_LIMITER: int = 66
const SNAP_PIT_NEXT_COMPOUND: int = 67
const SNAP_PIT_WING_REPAIR: int = 68
const SNAP_PIT_SPEED: int = 69
const SNAP_WING_LEFT: int = 70
const SNAP_WING_RIGHT: int = 71
const SNAP_WING_MAIN: int = 72
const SNAP_FLOOR_DAMAGE: int = 73
const SNAP_SUSPENSION_KNOCK: int = 74
const SNAP_GEARBOX_WEAR: int = 75
const SNAP_PU_WEAR: int = 76
const SNAP_RETIRED: int = 77
const SNAP_PENALTY_TIME: int = 78
const SNAP_TRACK_LIMITS: int = 79
const SNAP_JUMP_START: int = 80
const SNAP_CALLOUT_ID: int = 81
const SNAP_CALLOUT_TIMER: int = 82
const SNAP_QUALI_SEGMENT: int = 83
const SNAP_QUALI_TIME: int = 84
const SNAP_QUALI_ACTIVE: int = 85
const SNAP_BEST_S1: int = 86
const SNAP_BEST_S2: int = 87
const SNAP_BEST_S3: int = 88
const SNAP_SECTOR_STATUS: int = 89
const SNAP_DISTANCE_MODE: int = 90
const SNAP_CIRCUIT_ID: int = 91
const SNAP_PIT_STOPS: int = 92
const SNAP_COMPOUND_MASK: int = 93
const SNAP_MANDATORY_OK: int = 94
const SNAP_SC_LAPS: int = 95
const SNAP_TYRE_OPTIMAL: int = 96
const SNAP_WEATHER_PHASE: int = 97
const SNAP_PIT_REQUESTED: int = 98
const SNAP_SESSION_TIME: int = 99
const SNAP_PLAYER_FINISH_TIME: int = 100

# Car stride indices (relative to SnapshotLayout.SNAPSHOT_HEADER + car * CAR_STRIDE)
const CAR_ACTIVE: int = 0
const CAR_X: int = 1
const CAR_Y: int = 2
const CAR_HEADING: int = 3
const CAR_SPEED_KMH: int = 4
const CAR_LAP: int = 5
const CAR_POSITION: int = 6
const CAR_FINISHED: int = 7
const CAR_TEAM: int = 8
const CAR_ENGINE_BANK: int = 9
const CAR_COMPOUND: int = 10
const CAR_TYRE_WEAR: int = 11
const CAR_TYRE_TEMP: int = 12
const CAR_GAP_LEADER: int = 13
const CAR_GAP_AHEAD: int = 14
const CAR_LAST_LAP: int = 15
const CAR_BEST_LAP: int = 16
const CAR_PIT_STATE: int = 17
const CAR_DAMAGE: int = 18
const CAR_DRS_STATE: int = 19
const CAR_RETIRED: int = 20
const CAR_ELEVATION: int = 21
const CAR_IS_PLAYER: int = 22
const CAR_FINISH_TIME: int = 23

# Extra block indices (relative to EXTRA_BASE)
const EXTRA_SC_X: int = 0
const EXTRA_SC_Y: int = 1
const EXTRA_SC_HEADING: int = 2
const EXTRA_SC_SPEED: int = 3
const EXTRA_SC_ACTIVE: int = 4
const EXTRA_GHOST_X: int = 5
const EXTRA_GHOST_Y: int = 6
const EXTRA_GHOST_HEADING: int = 7
const EXTRA_GHOST_ACTIVE: int = 8
const EXTRA_GHOST_VALID: int = 9
