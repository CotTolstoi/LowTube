-- Offline verification harness for player/lowtube_osc.lua.
-- Executed inside bundled mpv with mocked mp modules so assertions never leak into real mpv state.

local real_mp = require 'mp'
local orig_print = function(...)
    local parts = {}
    for i = 1, select('#', ...) do parts[i] = tostring(select(i, ...)) end
    io.stdout:write(table.concat(parts, '\t') .. '\n')
    io.stdout:flush()
end
_G.print = orig_print

local pass_count = 0
local function check(ok, desc)
    if not ok then error('FAIL: ' .. desc, 2) end
    pass_count = pass_count + 1
    orig_print('PASS: ' .. desc)
end

local function format_ass_time(sec)
    sec = math.max(0, math.floor(tonumber(sec) or 0))
    local h = math.floor(sec / 3600)
    local m = math.floor((sec % 3600) / 60)
    local s = sec % 60
    if h > 0 then
        return string.format('%d:%02d:%02d', h, m, s)
    end
    return string.format('%02d:%02d', m, s)
end

local function install_harness(cfg)
    cfg = cfg or {}
    local osd_w = cfg.w or 1280
    local osd_h = cfg.h or 720
    local mock_now = 10.0

    local props = {
        ['pause'] = false,
        ['fullscreen'] = false,
        ['border'] = (cfg.border == nil) and true or cfg.border,
        ['title-bar'] = (cfg.title_bar == nil) and true or cfg.title_bar,
        ['window-maximized'] = false,
        ['idle-active'] = cfg.idle or false,
        ['display-fps'] = 60,
        ['volume'] = cfg.volume or 80,
        ['mute'] = false,
        ['vo-configured'] = true,
        ['playback-time'] = cfg.playback_time or 30,
        ['percent-pos'] = cfg.percent_pos,
        ['duration'] = cfg.duration,
        ['playtime-remaining'] = cfg.duration and (cfg.duration - (cfg.playback_time or 30)) or nil,
        ['time-remaining'] = cfg.duration and (cfg.duration - (cfg.playback_time or 30)) or nil,
        ['demuxer-cache-time'] = cfg.cache_time,
        ['demuxer-cache-state'] = cfg.cache_state,
        ['osd-scale-by-window'] = (cfg.scale_by_window ~= nil) and cfg.scale_by_window or false,
        ['options/osd-font'] = 'sans-serif',
        ['options/osc'] = false,
        ['osd-level'] = 1,
        ['playlist-count'] = cfg.playlist_count or 1, -- LowTube stages the second entry only near the end
        ['playlist-pos'] = cfg.playlist_pos or 0,
        ['seekable'] = (cfg.seekable == nil) and true or cfg.seekable,
        ['partially-seekable'] = cfg.partially_seekable or false,
        ['chapters'] = cfg.chapters or 0,
        ['chapter-list'] = cfg.chapter_list or {},
        ['loop-playlist'] = 'no',
        ['track-list'] = cfg.track_list or {},
        ['play-direction'] = 'forward',
        ['paused-for-cache'] = false,
    }
    if cfg.percent_pos == nil and cfg.duration and cfg.duration > 0 then
        props['percent-pos'] = 100 * (props['playback-time'] / cfg.duration)
    end

    local user_opts_override = cfg.user_opts or {}
    local timers = {}
    local commands = {}
    local string_commands = {}
    local events = {}
    local observers = {}
    local messages = {}
    local key_sections = {}
    local named_bindings = {}
    local binding_info = {}
    local mouse_areas = {}
    local osd_overlay = nil
    local osd_updates = 0
    local mouse_x, mouse_y = cfg.mouse_x or 640, cfg.mouse_y or 360

    local function run_cmdv(...)
        local args = { ... }
        commands[#commands + 1] = args
        if args[1] == 'cycle' and args[2] == 'pause' then
            props['pause'] = not props['pause']
        elseif args[1] == 'cycle' and args[2] == 'fullscreen' then
            props['fullscreen'] = not props['fullscreen']
            if observers['fullscreen'] then observers['fullscreen']('fullscreen', props['fullscreen']) end
        end
    end

    local mock_mp = {}
    function mock_mp.get_time() return mock_now end
    function mock_mp.get_osd_size() return osd_w, osd_h, (osd_h > 0 and (osd_w / osd_h) or 0) end
    function mock_mp.get_mouse_pos() return mouse_x, mouse_y end
    function mock_mp.set_mouse_area(x0, y0, x1, y1, name)
        mouse_areas[name] = { x1 = x0, y1 = y0, x2 = x1, y2 = y1 }
    end
    function mock_mp.get_property(k, d)
        local v = props[k]
        if v == nil then return d end
        return tostring(v)
    end
    function mock_mp.get_property_number(k, d)
        local v = tonumber(props[k])
        if v == nil then return d end
        return v
    end
    function mock_mp.get_property_bool(k, d)
        local v = props[k]
        if v == nil then return d end
        return v and true or false
    end
    function mock_mp.get_property_native(k, d)
        local v = props[k]
        if v == nil then return d end
        return v
    end
    function mock_mp.get_property_osd(k)
        if k == 'playback-time' then return format_ass_time(props['playback-time'] or 0) end
        if k == 'playback-time/full' then return format_ass_time(props['playback-time'] or 0) .. '.000' end
        if k == 'duration' then return format_ass_time(props['duration'] or 0) end
        if k == 'duration/full' then return format_ass_time(props['duration'] or 0) .. '.000' end
        if k == 'playtime-remaining' or k == 'time-remaining' then
            return format_ass_time(math.max(0, (props['duration'] or 0) - (props['playback-time'] or 0)))
        end
        if k == 'playtime-remaining/full' or k == 'time-remaining/full' then
            return format_ass_time(math.max(0, (props['duration'] or 0) - (props['playback-time'] or 0))) .. '.000'
        end
        return tostring(props[k] or '')
    end
    function mock_mp.set_property_native(k, v) props[k] = v end
    function mock_mp.set_property_number(k, v) props[k] = tonumber(v) end
    function mock_mp.set_property(k, v) props[k] = v end
    function mock_mp.del_property(k) props[k] = nil end
    function mock_mp.format_time(sec) return format_ass_time(sec) end
    function mock_mp.osd_message() end
    function mock_mp.command(cmd) string_commands[#string_commands + 1] = cmd end
    function mock_mp.commandv(...) run_cmdv(...) end
    function mock_mp.command_native(tbl)
        if tbl and tbl[1] == 'expand-text' then
            return cfg.title or 'Test Video Title'
        elseif tbl and tbl[1] == 'escape-ass' then
            return tbl[2] or ''
        end
        return true
    end
    function mock_mp.create_osd_overlay()
        local o = { res_x = 0, res_y = 0, data = '', z = 0 }
        function o:update() osd_updates = osd_updates + 1 end
        function o:remove() self.data = '' end
        osd_overlay = o
        return o
    end
    function mock_mp.add_timeout(timeout, fn)
        local t = { timeout = timeout or 0, fn = fn, enabled = true, fire_at = mock_now + (timeout or 0) }
        function t:kill() self.enabled = false end
        function t:resume()
            self.enabled = true
            self.fire_at = mock_now + (self.timeout or 0)
        end
        function t:is_enabled() return self.enabled end
        timers[#timers + 1] = t
        return t
    end
    function mock_mp.set_key_bindings(list, name, flags)
        local map = {}
        for _, entry in ipairs(list) do
            map[entry[1]] = { up = entry[2], down = entry[3] }
        end
        key_sections[name] = key_sections[name] or {}
        key_sections[name].list = list
        key_sections[name].map = map
        key_sections[name].flags = flags or 'default'
    end
    function mock_mp.enable_key_bindings(name, flags)
        key_sections[name] = key_sections[name] or {}
        key_sections[name].enabled = true
        key_sections[name].enable_flags = flags
    end
    function mock_mp.disable_key_bindings(name)
        key_sections[name] = key_sections[name] or {}
        key_sections[name].enabled = false
    end
    function mock_mp.add_key_binding(key, name, fn, flags)
        named_bindings[name] = fn
        binding_info[name] = { key = key, complex = flags and flags.complex }
    end
    function mock_mp.register_script_message(name, fn) messages[name] = fn end
    function mock_mp.register_event(name, fn)
        local prev = events[name]
        events[name] = function(...) if prev then prev(...) end; fn(...) end
    end
    function mock_mp.observe_property(name, _, fn)
        local prev = observers[name]
        observers[name] = function(...) if prev then prev(...) end; fn(...) end
    end
    function mock_mp.unobserve_property() end

    local mock_assdraw = {
        ass_new = function()
            local a = { text = '' }
            function a:new_event()
                if #self.text > 0 then
                    self.text = self.text .. '\n'
                end
            end
            function a:pos(x, y) self.text = self.text .. string.format('{\\pos(%.2f,%.2f)}', x, y) end
            function a:an(v) self.text = self.text .. string.format('{\\an%d}', v) end
            function a:append(s) self.text = self.text .. tostring(s or '') end
            function a:draw_start() end
            function a:draw_stop() end
            function a:rect_cw(x0, y0, x1, y1)
                self.text = self.text .. string.format('[RECT:%.1f,%.1f,%.1f,%.1f]', x0, y0, x1, y1)
            end
            function a:rect_ccw(x0, y0, x1, y1)
                self.text = self.text .. string.format('[RECTCCW:%.1f,%.1f,%.1f,%.1f]', x0, y0, x1, y1)
            end
            function a:round_rect_cw(x0, y0, x1, y1, r1)
                self.text = self.text .. string.format('[RRECT:%.1f,%.1f,%.1f,%.1f,r=%.1f]', x0, y0, x1, y1, r1 or 0)
            end
            function a:round_rect_ccw(x0, y0, x1, y1, r1)
                self.text = self.text .. string.format('[RRECTCCW:%.1f,%.1f,%.1f,%.1f,r=%.1f]', x0, y0, x1, y1, r1 or 0)
            end
            function a:hexagon_cw() end
            function a:hexagon_ccw() end
            function a:move_to() end
            function a:line_to() end
            function a:merge(other) self.text = self.text .. (other and other.text or '') end
            return a
        end
    }
    local mock_msg = { trace = function() end, debug = function() end, info = function() end, warn = function() end, error = function() end }
    local mock_options = {
        read_options = function(tbl)
            for k, v in pairs(user_opts_override) do
                tbl[k] = v
            end
        end
    }

    _G.mp = mock_mp
    package.loaded['mp'] = mock_mp
    package.loaded['mp.assdraw'] = mock_assdraw
    package.loaded['mp.msg'] = mock_msg
    package.loaded['mp.options'] = mock_options
    package.preload['mp'] = function() return mock_mp end
    package.preload['mp.assdraw'] = function() return mock_assdraw end
    package.preload['mp.msg'] = function() return mock_msg end
    package.preload['mp.options'] = function() return mock_options end

    dofile('player/lowtube_osc.lua')

    local function pump_timers()
        while true do
            local next_t = nil
            for _, t in ipairs(timers) do
                if t.enabled and t.fire_at <= mock_now + 1e-9 then
                    if next_t == nil or t.fire_at < next_t.fire_at then
                        next_t = t
                    end
                end
            end
            if not next_t then break end
            next_t.enabled = false
            next_t.fn()
        end
    end

    local h = {
        props = props,
        commands = commands,
        string_commands = string_commands,
        events = events,
        observers = observers,
        messages = messages,
        key_sections = key_sections,
        named_bindings = named_bindings,
        binding_info = binding_info,
        mouse_areas = mouse_areas,
        set_mouse = function(x, y) mouse_x, mouse_y = x, y end,
        advance_time = function(dt)
            mock_now = mock_now + dt
            pump_timers()
        end,
        pump = pump_timers,
        osd = function() return osd_overlay and osd_overlay.data or '' end,
        osd_updates = function() return osd_updates end,
        set_prop = function(k, v)
            props[k] = v
            if observers[k] then observers[k](k, v) end
        end,
        resize = function(w, h_new)
            osd_w, osd_h = w, h_new
            if observers['osd-dimensions'] then observers['osd-dimensions']('osd-dimensions', true) end
            mock_now = mock_now + 0.02
            pump_timers()
        end,
        move_mouse = function(x, y)
            mouse_x, mouse_y = x, y
            if key_sections['showhide'] and key_sections['showhide'].enabled and key_sections['showhide'].map['mouse_move'] then
                key_sections['showhide'].map['mouse_move'].up()
            end
            mock_now = mock_now + 0.02
            pump_timers()
        end,
        canvas_down = function(x, y)
            mouse_x, mouse_y = x, y
            named_bindings['canvas-click']({ event = 'down', is_mouse = true })
        end,
        canvas_up = function(x, y, canceled)
            mouse_x, mouse_y = x, y
            named_bindings['canvas-click']({ event = 'up', is_mouse = true, canceled = canceled or false })
        end,
        canvas_dbl = function(x, y)
            mouse_x, mouse_y = x, y
            key_sections['canvas'].map['mbtn_left_dbl'].up()
        end,
        input_click = function(x, y)
            mouse_x, mouse_y = x, y
            key_sections['input'].map['mbtn_left'].down()
            key_sections['input'].map['mbtn_left'].up()
            pump_timers()
        end,
        input_right_click = function(x, y)
            mouse_x, mouse_y = x, y
            key_sections['input'].map['mbtn_right'].down()
            key_sections['input'].map['mbtn_right'].up()
            pump_timers()
        end,
        input_press = function(x, y, button)
            mouse_x, mouse_y = x, y
            local binding = key_sections['input'].map[button]
            if binding.down then binding.down() end
            binding.up()
            pump_timers()
        end,
        wc_click = function(x, y)
            mouse_x, mouse_y = x, y
            key_sections['window-controls'].map['mbtn_left'].down()
            key_sections['window-controls'].map['mbtn_left'].up()
            pump_timers()
        end,
    }

    events['start-file']()
    if cfg.cache_state and observers['demuxer-cache-state'] then
        observers['demuxer-cache-state']('demuxer-cache-state', cfg.cache_state)
    end
    pump_timers()
    return h
end

local function run_tests()
-- 1. Canvas click-to-pause + debounce + idle no-op
do
    local h = install_harness({ duration = 120, playback_time = 30 })
    h.move_mouse(500, 200)
    h.canvas_down(500, 200)
    h.advance_time(0.05)
    h.canvas_up(500, 200)
    check(h.props['pause'] == false, 'pause waits for 0.20s click debounce before toggling')
    h.advance_time(0.21)
    check(h.props['pause'] == true, 'canvas single click toggles pause after 0.20s debounce')

    h.canvas_down(500, 200)
    h.advance_time(0.05)
    h.canvas_up(500, 200)
    h.advance_time(0.21)
    check(h.props['pause'] == false, 'second canvas click resumes playback cleanly')

    h.set_prop('idle-active', true)
    h.canvas_down(500, 200)
    h.advance_time(0.04)
    h.canvas_up(500, 200)
    h.advance_time(0.25)
    check(h.props['pause'] == false, 'canvas click does nothing when idle-active is true')
end

-- 2. Double-click fullscreen: fast (<0.20s) and race-window (0.21-0.40s) + keybind priority
do
    local h = install_harness({ duration = 120, playback_time = 30 })
    check(h.key_sections['canvas'].flags == 'default', 'canvas section uses non-forced default priority')
    check(h.key_sections['input'].flags == 'force', 'OSC input section uses force priority above canvas')
    check(h.key_sections['window-controls'].flags == 'force', 'window-controls section uses force priority above canvas')

    -- Fast double-click (< 0.20s)
    h.move_mouse(500, 200)
    h.canvas_down(500, 200)
    h.advance_time(0.04)
    h.canvas_up(500, 200)
    h.advance_time(0.05)
    h.canvas_down(500, 200)
    h.canvas_dbl(500, 200)
    h.advance_time(0.03)
    h.canvas_up(500, 200) -- trailing up within 0.30s suppress window
    h.advance_time(0.30)
    check(h.props['fullscreen'] == true and h.props['pause'] == false,
          'fast double-click cancels pause timer, suppresses trailing up, and toggles fullscreen')

    -- Slow double-click (within mpv 300ms default window after 0.20s timer already fired)
    h.canvas_down(500, 200)
    h.advance_time(0.03)
    h.canvas_up(500, 200)
    h.advance_time(0.22) -- 0.20s timer fired -> pause temporarily true
    check(h.props['pause'] == true, 'slow double-click precondition: pause timer fired at 0.22s')
    h.canvas_down(500, 200)
    h.canvas_dbl(500, 200)
    h.advance_time(0.04)
    h.canvas_up(500, 200)
    h.advance_time(0.30)
    check(h.props['fullscreen'] == false and h.props['pause'] == false,
          'double-click within 0.40s reverts premature canvas pause and leaves playback playing')
end

-- 3. Guardrail #1 & #4: mpv reuse timer cancel (end-file / idle-active) & orphan up suppression
do
    local h = install_harness({ duration = 120, playback_time = 30 })
    h.canvas_down(400, 200)
    h.advance_time(0.04)
    h.canvas_up(400, 200)
    h.events['end-file']()
    h.advance_time(0.25)
    check(h.props['pause'] == false, 'end-file cancels pending canvas pause timer across mpv reuse')

    h.canvas_down(400, 200)
    h.advance_time(0.04)
    h.canvas_up(400, 200)
    h.set_prop('idle-active', true)
    h.advance_time(0.25)
    check(h.props['pause'] == false, 'idle-active cancels pending canvas pause timer')

    -- Orphan up (no prior canvas down, e.g. closing lowtube.lua quick menu on down)
    h.set_prop('idle-active', false)
    h.canvas_up(400, 200)
    h.advance_time(0.25)
    check(h.props['pause'] == false, 'orphan canvas mbtn_left up without prior down does not toggle pause')
end

-- 4. Guardrail #2: Borderless drag (>5px) is left to mpv + long-press (>0.35s) suppression
do
    local h = install_harness({ border = false, title_bar = false, duration = 120, playback_time = 30 })
    h.move_mouse(400, 200)
    h.canvas_down(400, 200)
    h.move_mouse(415, 212) -- > 5px drag while borderless
    local saw_vo_drag = false
    for _, c in ipairs(h.commands) do
        if c[1] == 'begin-vo-dragging' then saw_vo_drag = true end
    end
    h.canvas_up(415, 212)
    h.advance_time(0.25)
    check(not saw_vo_drag and h.props['pause'] == false,
          'borderless canvas drag (>5px) leaves the window drag to mpv and suppresses pause toggle')

    -- Drag in mouse up delta even without intermediate mouse_move
    h.canvas_down(400, 200)
    h.advance_time(0.05)
    h.canvas_up(410, 200)
    h.advance_time(0.25)
    check(h.props['pause'] == false, 'release drag (>5px delta) suppresses pause toggle')

    -- mpv's own window drag cancels the held button as soon as its deadzone is passed
    check(h.binding_info['canvas-click'].key == 'mbtn_left' and h.binding_info['canvas-click'].complex == true
          and h.key_sections['canvas'].map['mbtn_left'] == nil, 'canvas click binding is told about canceled presses')
    h.canvas_down(400, 200)
    h.advance_time(0.05)
    h.canvas_up(403, 200, true)
    h.advance_time(0.25)
    check(h.props['pause'] == false, 'press canceled by the native window drag never toggles pause')
    h.canvas_down(400, 200)
    h.advance_time(0.05)
    h.canvas_up(404, 200)
    h.advance_time(0.25)
    check(h.props['pause'] == true and h.props['input-dragging-deadzone'] == 6,
          'click with up to 5px of jitter still pauses and stays below the native drag deadzone')
    h.set_prop('pause', false)

    -- Long press (dx=0, dy=0, hold > 0.35s)
    h.canvas_down(400, 200)
    h.advance_time(0.40)
    h.canvas_up(400, 200)
    h.advance_time(0.25)
    check(h.props['pause'] == false, 'long press (>0.35s) suppresses pause toggle')
end

-- 5. Hitbox isolation: OSC bottom bar & window-controls clicks never trigger canvas pause
do
    local h = install_harness({ border = false, title_bar = false, duration = 120, playback_time = 30 })
    h.move_mouse(600, 695) -- inside bottombar y = 666..720
    h.canvas_down(600, 695)
    h.canvas_up(600, 695)
    h.advance_time(0.25)
    check(h.props['pause'] == false, 'clicks inside visible bottom OSC hitbox never trigger canvas pause')

    h.canvas_down(1240, 15) -- inside window-controls area
    h.canvas_up(1240, 15)
    h.advance_time(0.25)
    check(h.props['pause'] == false, 'clicks inside window-controls hitbox never trigger canvas pause')
end

-- 6. YouTube-style seekbar rendering, hover expansion, buffered clamping, tooltip clamping, live stream, hidden OSC
do
    local h = install_harness({
        duration = 100,
        playback_time = 30,
        cache_state = { ['seekable-ranges'] = { { ['start'] = 10, ['end'] = 150 } }, ['cache-duration'] = 42 }
    })
    h.move_mouse(500, 300) -- OSC visible, seekbar NOT hovered
    local idle_osd = h.osd()
    check(idle_osd:find('\\1c&H3300FF&', 1, true) ~= nil, 'seekbar uses crisp YouTube red (#FF0033 -> &H3300FF&) played fill')
    check(idle_osd:find('[RECT:0.0,0.0,1256.0,4.0]', 1, true) ~= nil, 'seekbar idle track renders at 4px height')
    -- Buffered segment clamped cleanly to [pos=30%, duration=100%] -> width = 0.70 * 1256 = 879.2
    check(idle_osd:find('[RECT:0.0,0.0,879.2,4.0]', 1, true) ~= nil,
          'seekRanges buffered segment is clamped cleanly to [pos, duration]')
    check(idle_osd:find('[RRECT:', 1, true) == nil or idle_osd:find('r=6.0', 1, true) == nil,
          'seekbar knob stays hidden when seekbar is not hovered')

    -- Hover over seekbar near left edge (x=14) -> expands to 6px + r=6 knob + horizontally clamped tooltip
    h.move_mouse(14, 675) -- seekbar hitbox y = 668..684, x = 12..1268
    local hover_left = h.osd()
    check(hover_left:find('[RECT:0.0,0.0,1256.0,6.0]', 1, true) ~= nil, 'seekbar expands to 6px on hover')
    check(hover_left:find('r=6.0', 1, true) ~= nil, 'seekbar shows r=6 circular scrub knob on hover')
    local ltx = tonumber(hover_left:match('{\\pos%(([%d%.]+),[%d%.]+%)}{\\an2}[^\n]+00:00'))
    check(ltx ~= nil and ltx >= 44, 'left-edge seekbar hover tooltip is clamped inside viewport margin')

    -- Hover near right edge (x=1266)
    h.move_mouse(1266, 675)
    local hover_right = h.osd()
    local rtx = tonumber(hover_right:match('{\\pos%(([%d%.]+),[%d%.]+%)}{\\an2}[^\n]+01:39'))
    check(rtx ~= nil and rtx <= 1236, 'right-edge seekbar hover tooltip is clamped inside viewport margin')

    -- Fallback to demuxer-cache-time when seekable-ranges is empty
    local h_fb = install_harness({ duration = 100, playback_time = 20, cache_time = 65 })
    h_fb.move_mouse(500, 300)
    local fb_osd = h_fb.osd()
    -- Buffered [20%, 65%] of 1256 = 0.45 * 1256 = 565.2
    check(fb_osd:find('[RECT:0.0,0.0,565.2,4.0]', 1, true) ~= nil,
          'demuxer-cache-time fallback draws clamped buffered segment')

    -- Live stream safety (duration = nil and duration = 0)
    local h_live_nil = install_harness({ duration = nil, playback_time = 15, percent_pos = 0 })
    h_live_nil.move_mouse(500, 675)
    local live_osd = h_live_nil.osd()
    check(live_osd:find('[RECT:0.0,0.0,1256.0,6.0]', 1, true) ~= nil and live_osd:find('nan', 1, true) == nil,
          'live stream (duration=nil) renders seekbar cleanly without NaN')

    local h_live_zero = install_harness({ duration = 0, playback_time = 15, percent_pos = 50 })
    h_live_zero.move_mouse(500, 675)
    check(h_live_zero.osd():find('nan', 1, true) == nil, 'live stream (duration=0) renders safely without NaN')

    -- Zero ASS churn when hidden
    h.messages['osc-visibility']('never', true)
    h.advance_time(0.02)
    local hidden_osd = h.osd()
    local updates_before = h.osd_updates()
    h.set_prop('playback-time', 31)
    h.advance_time(0.02)
    check(hidden_osd == '' and h.osd() == '' and h.osd_updates() == updates_before,
          'hidden OSC clears OSD and performs zero ASS updates on playback ticks')
end

-- 7. Narrow & wide layout non-overlap (Guardrail #3) + progressive hiding at 480x270
do
    local function extract_row2_intervals(ass_text, row_y, has_title_text)
        local list = {}
        -- Slider hitbox background line has track_h=4 at y=(row_y-2); x from 12..x2, width=56
        for px, py in ass_text:gmatch('{\\pos%(([%d%.]+),([%d%.]+)%)}{\\an7}{\\bord0\\shad0\\blur0\\1c&HFFFFFF&}{\\1a&HCD&[^}]+}%[RECT:0%.0,0%.0,56%.0,4%.0%]') do
            if math.abs(tonumber(py) - (row_y - 2)) < 2 then
                local x = tonumber(px)
                list[#list + 1] = { name = 'volume_slider', x1 = x, x2 = x + 56 }
            end
        end
        for px, py in ass_text:gmatch('{\\pos%(([%d%.]+),([%d%.]+)%)}{\\an5}{\\blur0\\bord0\\shad0\\fscx100\\fscy100[^\n]+{\\p4}') do
            if math.abs(tonumber(py) - row_y) <= 2 then
                local cx = tonumber(px)
                list[#list + 1] = { name = 'audio_track', x1 = cx - 12, x2 = cx + 12 }
            end
        end
        for px, py, an, rest in ass_text:gmatch('{\\pos%(([%d%.]+),([%d%.]+)%)}{\\an([46])}([^\n]+)') do
            local x, y, a = tonumber(px), tonumber(py), tonumber(an)
            if math.abs(y - row_y) <= 2 then
                local w, label = 22, 'btn'
                if rest:find('fs22', 1, true) then w, label = 26, 'play_pause'
                elseif rest:find('00:30', 1, true) or rest:find('00:25', 1, true) then w, label = rest:find('.000', 1, true) and 92 or 58, 'tc_left'
                elseif rest:find('02:00', 1, true) or rest:find('-01:', 1, true) then w, label = rest:find('.000', 1, true) and 96 or 64, 'tc_right'
                elseif rest:find('Cache:', 1, true) then w, label = 92, 'cache'
                elseif has_title_text and rest:find(has_title_text, 1, true) then
                    local cx1, cx2 = rest:match('\\clip%(([%d%.]+),[^,]+,([%d%.]+),')
                    w = (cx1 and cx2) and (tonumber(cx2) - tonumber(cx1)) or 80
                    label = 'title'
                elseif rest:find('mpv%-osd%-symbols') then
                    -- distinguish 26px fullscreen vs 24px volume vs 20/22 prev/next
                    w = (x > 1100 or (x > 350 and #list > 5)) and 26 or 22
                    label = 'sym'
                end
                local x1 = (a == 6) and (x - w) or x
                local x2 = (a == 6) and x or (x + w)
                list[#list + 1] = { name = label, x1 = x1, x2 = x2 }
            end
        end
        table.sort(list, function(p, q) return p.x1 < q.x1 end)
        for i = 2, #list do
            if list[i].x1 < list[i - 1].x2 - 0.5 then
                return false, list[i - 1].name .. ' overlaps ' .. list[i].name .. ' (' .. list[i - 1].x2 .. ' > ' .. list[i].x1 .. ')', list
            end
        end
        return true, nil, list
    end

    local h_wide = install_harness({
        w = 1280, h = 720, duration = 120, playback_time = 25, chapters = 2,
        title = 'Wide Title Check',
        cache_state = { ['seekable-ranges'] = { { ['start'] = 0, ['end'] = 80 } }, ['cache-duration'] = 55 }
    })
    h_wide.move_mouse(500, 300)
    local wide_osd = h_wide.osd()
    check(wide_osd:find('Wide Title Check', 1, true) ~= nil, '1280x720 shows title')
    check(wide_osd:find('Cache:', 1, true) ~= nil, '1280x720 shows cache readout')
    check(wide_osd:find('[RECT:0.0,0.0,56.0,4.0]', 1, true) ~= nil, '1280x720 shows volume_slider')
    local ok_wide, err_wide = extract_row2_intervals(wide_osd, 702, 'Wide Title Check')
    check(ok_wide, '1280x720 Row 2 controls have non-overlapping geometry' .. (err_wide and (': ' .. err_wide) or ''))

    -- 480x270 with cache -> hides title and cache cleanly without overlap
    local h_narrow = install_harness({
        w = 480, h = 270, duration = 120, playback_time = 25, chapters = 0,
        title = 'Narrow Title Check',
        cache_state = { ['seekable-ranges'] = { { ['start'] = 0, ['end'] = 80 } }, ['cache-duration'] = 55 }
    })
    h_narrow.move_mouse(200, 150)
    local narrow_osd = h_narrow.osd()
    check(narrow_osd:find('Narrow Title Check', 1, true) == nil, '480x270 progressively hides title')
    check(narrow_osd:find('Cache:', 1, true) == nil, '480x270 progressively hides cache when tight')
    local ok_narrow, err_narrow = extract_row2_intervals(narrow_osd, 252, 'Narrow Title Check')
    check(ok_narrow, '480x270 Row 2 controls have non-overlapping geometry' .. (err_narrow and (': ' .. err_narrow) or ''))

    -- 480x270 with chapters AND milliseconds -> hides volume_slider too while keeping volume button
    local h_squeezed = install_harness({
        w = 480, h = 270, duration = 120, playback_time = 25, chapters = 3,
        title = 'Squeezed Title',
        user_opts = { timems = true },
        cache_state = { ['seekable-ranges'] = { { ['start'] = 0, ['end'] = 80 } }, ['cache-duration'] = 55 }
    })
    h_squeezed.move_mouse(200, 150)
    local squeezed_osd = h_squeezed.osd()
    check(squeezed_osd:find('[RECT:0.0,0.0,56.0,4.0]', 1, true) == nil,
          '480x270 with chapters+ms progressively hides volume_slider while retaining volume button')
    check(squeezed_osd:find('{\\p4}', 1, true) ~= nil and squeezed_osd:find('{\\p0}', 1, true) ~= nil,
          '480x270 keeps vector settings gear button accessible')

    -- Tall portrait windows: the time label, then the chapter buttons, give way before they cover the gear
    for _, case in ipairs({
        { w = 324, chapters = 0, ms = false, time = true },
        { w = 324, chapters = 3, ms = false, time = false },
        { w = 324, chapters = 3, ms = true, time = false, no_chapters = true },
        { w = 405, chapters = 3, ms = false, time = true },
        { w = 405, chapters = 3, ms = true, time = false },
    }) do
        local name = case.w .. 'x720 with ' .. case.chapters .. ' chapters' .. (case.ms and ' and milliseconds' or '')
        local h_tall = install_harness({ w = case.w, h = 720, duration = 120, playback_time = 25, chapters = case.chapters, user_opts = { timems = case.ms } })
        h_tall.move_mouse(100, 400)
        local scale = math.max(340, case.w) / case.w
        local ok_tall, err_tall, list = extract_row2_intervals(h_tall.osd(), 720 * scale - 18, nil)
        check(ok_tall, name .. ' keeps Row 2 controls apart' .. (err_tall and (': ' .. err_tall) or ''))
        local shown, buttons, gear = false, 0, nil
        for _, item in ipairs(list) do
            if item.name == 'tc_right' then shown = true end
            if item.name == 'sym' then buttons = buttons + 1 end
            if item.name == 'audio_track' then gear = (item.x1 + item.x2) / 2 end
        end
        -- previous, next, volume and fullscreen, plus both chapter buttons when they fit
        check(shown == case.time and buttons == ((case.chapters > 0 and not case.no_chapters) and 6 or 4), name .. ' hides only what does not fit')
        h_tall.input_click(gear / scale, 720 - 18 / scale)
        check(h_tall.commands[#h_tall.commands] ~= nil and h_tall.commands[#h_tall.commands][2] == 'lowtube-menu-toggle', name .. ' keeps the settings gear clickable')
    end
end

-- 8. Merged ASS event integrity + vector gear icon hover & IPC hooks
do
    local function count_max_pos_per_line(ass_text)
        local max_pos = 0
        for line in (ass_text .. '\n'):gmatch('([^\n]*)\n') do
            local cnt = 0
            for _ in line:gmatch('{\\pos%(') do cnt = cnt + 1 end
            if cnt > max_pos then max_pos = cnt end
        end
        return max_pos
    end

    local h = install_harness({ border = false, title_bar = false, duration = 120, playback_time = 25 })
    h.move_mouse(500, 300)
    local idle_osd = h.osd()

    check(count_max_pos_per_line(idle_osd) <= 1,
          'every merged ASS event line contains at most one \\pos(...) tag (no stray strip merge under volume_slider or audio_track)')
    check(idle_osd:find('⚙', 1, true) == nil and idle_osd:find('Segoe UI Symbol', 1, true) == nil,
          'bottom OSC does not emit raw Unicode ⚙ fallback glyph or Segoe UI Symbol font tag')
    check(idle_osd:find('{\\an5}{\\blur0\\bord0\\shad0\\fscx100\\fscy100\\1c&HD8D8D8&}', 1, true) ~= nil
          and idle_osd:find('{\\p4}m 54 4 ', 1, true) ~= nil
          and idle_osd:find('{\\p0}', 1, true) ~= nil,
          'settings button renders crisp idle vector ASS gear with \\bord0\\shad0\\fscx100\\fscy100 and closing {\\p0}')

    -- Hover-enter brightens vector gear; hover-leave restores idle tint
    h.move_mouse(1222, 702)
    local hover_osd = h.osd()
    check(hover_osd:find('{\\an5}{\\blur0\\bord0\\shad0\\fscx100\\fscy100\\1c&HFFFFFF&}', 1, true) ~= nil,
          'vector gear brightens cleanly to #FFFFFF on hover-enter')
    h.move_mouse(500, 300)
    local unhover_osd = h.osd()
    check(unhover_osd:find('{\\an5}{\\blur0\\bord0\\shad0\\fscx100\\fscy100\\1c&HD8D8D8&}', 1, true) ~= nil,
          'vector gear restores #D8D8D8 on hover-leave')

    -- Hidden OSC performs zero ASS updates on mouse move / tick
    h.messages['osc-visibility']('never', true)
    h.advance_time(0.02)
    local updates_hidden = h.osd_updates()
    h.move_mouse(1222, 702)
    h.set_prop('playback-time', 26)
    h.advance_time(0.02)
    check(h.osd() == '' and h.osd_updates() == updates_hidden,
          'hidden OSC triggers zero redraws on gear hover coordinates or playback ticks')

    -- Restore visible OSC for IPC button click verification
    h.messages['osc-visibility']('auto', true)
    h.move_mouse(500, 300)

    -- close-player -> lowtube-stop
    h.named_bindings['close-player']()
    check(h.commands[#h.commands][1] == 'script-message' and h.commands[#h.commands][2] == 'lowtube-stop',
          'close-player sends lowtube-stop')

    -- audio_track gear button (right side: xR0=1268, fullscreen=1242..1268, audio_track=1210..1234, row_y=702)
    h.input_click(1222, 702)
    check(h.commands[#h.commands][1] == 'script-message' and h.commands[#h.commands][2] == 'lowtube-menu-toggle',
          'clicking settings gear button sends lowtube-menu-toggle')

    -- right click on gear -> lowtube-settings
    h.input_right_click(1222, 702)
    check(h.string_commands[#h.string_commands] == 'script-message lowtube-settings',
          'right-clicking OSC button sends lowtube-settings')

    -- The old audio-track selector's wheel and middle-click actions would switch the only audio track off
    local before_gear, before_host = #h.string_commands, #h.commands
    for _, button in ipairs({ 'wheel_down', 'wheel_up', 'mbtn_mid', 'shift+mbtn_left' }) do h.input_press(1222, 702, button) end
    check(#h.string_commands == before_gear and #h.commands == before_host, 'wheel and middle click on the settings gear never change the audio track')

    -- chapter_next must go through the host script, which knows about the last chapter
    local h_chapters = install_harness({ w = 1280, h = 720, duration = 120, playback_time = 25, chapters = 2 })
    h_chapters.move_mouse(500, 300)
    local chapter_command
    for x = 60, 400, 4 do
        h_chapters.input_click(x, 702)
        local last = h_chapters.string_commands[#h_chapters.string_commands] or ''
        if last:find('chapter', 1, true) and not last:find('-1', 1, true) then chapter_command = last end
    end
    check(chapter_command == 'script-message lowtube-next-chapter', 'clicking chapter_next never sends a raw chapter step')

    h = install_harness({ border = false, title_bar = false, duration = 120, playback_time = 25 })
    h.move_mouse(500, 300)
    -- playlist_next (x = 12 + 26 + 6 + 20 + 4 = 68..90, row_y=702)
    h.input_click(78, 702)
    check(h.string_commands[#h.string_commands] == 'script-message lowtube-next-request',
          'clicking playlist_next sends lowtube-next-request')
    for _, case in ipairs({ { 2, 0 }, { 2, 1 } }) do
        h = install_harness({ duration = 120, playback_time = 25, playlist_count = case[1], playlist_pos = case[2] })
        h.move_mouse(500, 300)
        h.input_click(78, 702)
        check(h.string_commands[#h.string_commands] == 'script-message lowtube-next-request',
              'playlist_next works at native playlist entry ' .. (case[2] + 1) .. ' of ' .. case[1])
    end
end

-- 9. Previous and play/pause never step or loop mpv's own playlist, which LowTube does not queue in
do
    local h = install_harness({ duration = 120, playback_time = 25, playlist_count = 2, playlist_pos = 1 })
    h.move_mouse(500, 300)
    h.input_click(54, 702) -- playlist_prev x = 44..64
    check(#h.string_commands == 1 and h.string_commands[1] == 'seek 0 absolute',
          'clicking playlist_prev restarts the current video instead of reopening the finished playlist entry')
    h = install_harness({ duration = 120, playback_time = 25, playlist_count = 1 })
    h.move_mouse(500, 300)
    h.input_click(54, 702)
    check(h.string_commands[1] == 'seek 0 absolute', 'playlist_prev restarts the only playlist entry')
    h.input_press(25, 702, 'mbtn_mid')
    check(#h.string_commands == 1, 'middle click on play_pause does not loop the native playlist')
    for name, cfg in pairs({
        ['no duration'] = { playback_time = 25 },
        ['unseekable media'] = { duration = 120, playback_time = 25, seekable = false },
        ['a live cache window'] = { duration = 120, playback_time = 25, partially_seekable = true },
    }) do
        h = install_harness(cfg)
        h.move_mouse(500, 300)
        h.input_click(54, 702)
        check(#h.string_commands == 0, 'playlist_prev is disabled for ' .. name)
    end
end
end

local ok, err = xpcall(run_tests, function(e) return debug.traceback(e, 2) end)
if not ok then
    io.stderr:write(tostring(err) .. '\n')
    io.stderr:flush()
    real_mp.commandv('quit', '1')
    return
end

orig_print('ALL OSC LUA CHECKS PASSED (' .. pass_count .. ')')
real_mp.commandv('quit', '0')
