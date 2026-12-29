-- Offline verification harness for player/lowtube.lua and benchmark/sample.lua.
-- Executed inside bundled mpv with mocked mp modules so assertions never leak into real mpv state.

local orig_print = function(...)
    local parts = {}
    for i = 1, select('#', ...) do parts[i] = tostring(select(i, ...)) end
    io.stdout:write(table.concat(parts, '\t') .. '\n')
end
_G.print = orig_print

local n = 0
local function check(ok, desc)
    if not ok then error('FAIL: ' .. desc, 2) end
    n = n + 1
    print('PASS: ' .. desc)
end

local function install_mocks(opts)
    local paused = opts and opts.paused or false
    local has_video = (opts == nil or opts.video == nil) and true or opts.video
    local enabled = (opts == nil or opts.enabled == nil) and true or opts.enabled

    events, bindings, binding_names, props, timers, timeouts, commands, messages, hooks, observers = {}, {}, {}, {}, {}, {}, {}, {}, {}, {}
    now = 0
    last_osd = nil
    overlay_text = nil
    diagnostic_values = nil
    native_command = nil
    payload = nil
    mouse_x, mouse_y = 0, 0

    local mock_mp = {}
    function mock_mp.get_property_native(k) return props[k] end
    function mock_mp.get_property(k, d)
        local v = props[k]
        if type(v) == 'boolean' then return v and 'yes' or 'no' end
        return v ~= nil and tostring(v) or d
    end
    function mock_mp.observe_property(k, t, fn) observers[k] = fn end
    function mock_mp.set_property_native(k, v) props[k] = v end
    function mock_mp.set_property(k, v) props[k] = v end
    function mock_mp.get_property_number(k, d) return tonumber(props[k]) or d end
    function mock_mp.get_osd_size() return 1280, 720 end
    function mock_mp.get_mouse_pos() return mouse_x or 0, mouse_y or 0 end
    function mock_mp.remove_key_binding(name)
        for k, v in pairs(binding_names) do
            if v == name then bindings[k] = nil end
        end
    end
    function mock_mp.create_osd_overlay()
        local o = {}
        function o:update() overlay_text = self.data end
        function o:remove() overlay_text = nil end
        return o
    end
    function mock_mp.get_time() return now end
    function mock_mp.log() end
    function mock_mp.osd_message(s, t) last_osd = s end
    function mock_mp.commandv(...) commands[#commands + 1] = { ... } end
    function mock_mp.register_script_message(k, f) messages[k] = f end
    function mock_mp.command_native(c) native_command = c; return true end
    function mock_mp.add_hook(name, p, f) hooks[name] = f end
    function mock_mp.register_event(k, f)
        local old = events[k]
        events[k] = function(...) if old then old(...) end; f(...) end
    end
    function mock_mp.add_key_binding(k, name, f) bindings[k] = f end
    function mock_mp.add_forced_key_binding(k, name, f)
        bindings[k] = f
        binding_names[k] = name
    end
    function mock_mp.add_periodic_timer(interval, f)
        local t = { active = true, fn = f }
        function t:kill() self.active = false end
        timers[#timers + 1] = t
        return t
    end
    function mock_mp.add_timeout(delay, f)
        local t = { active = true, fn = f }
        function t:kill() self.active = false end
        timeouts[#timeouts + 1] = t
        return t
    end

    local mock_assdraw = {
        ass_new = function()
            local a = { text = '' }
            function a:new_event() end
            function a:append(s) self.text = self.text .. s end
            function a:draw_start() end
            function a:draw_stop() end
            function a:rect_cw() end
            return a
        end
    }
    local mock_utils = {
        parse_json = function() return payload end,
        format_json = function(t) diagnostic_values = t; return '{}' end
    }
    local mock_options = {
        read_options = function(o, id) o.safe_seek = enabled end
    }

    -- Explicitly override package.loaded and global mp before loading scripts.
    _G.mp = mock_mp
    package.loaded['mp'] = mock_mp
    package.preload['mp'] = function() return mock_mp end
    package.loaded['mp.options'] = mock_options
    package.preload['mp.options'] = function() return mock_options end
    package.loaded['mp.utils'] = mock_utils
    package.preload['mp.utils'] = function() return mock_utils end
    package.loaded['mp.assdraw'] = mock_assdraw
    package.preload['mp.assdraw'] = function() return mock_assdraw end

    props['pause'] = paused
    props['seeking'] = true
    if has_video then props['current-tracks/video'] = { id = 1 } end
end

local function tick(seconds)
    now = now + seconds
    for _, t in ipairs(timers) do
        if t.active then t.fn() end
    end
end

-- The user has stopped seeking: a backward seek that needs it reopens the stream now.
local function settle()
    local due = timeouts
    timeouts = {}
    for _, t in ipairs(due) do if t.active then t.active = false; t.fn() end end
end

local function fixture(opts)
    install_mocks(opts)
    dofile('player/lowtube.lua')
end

local function run_all()
    -- Seek guard checks
    fixture()
    events['seek'](); check(props['pause'], 'seeking freezes audio immediately')
    tick(3); check(props['pause'], 'time alone cannot release sound before video restart')
    events['playback-restart'](); tick(0.1); check(props['pause'], 'restart event cannot override seeking=true')
    props['seeking'] = false; tick(0.1); check(not props['pause'], 'ready video resumes originally playing media')

    fixture({ paused = true })
    events['seek'](); events['playback-restart'](); props['seeking'] = false; tick(0.1)
    check(props['pause'], 'original user pause is preserved')

    fixture()
    events['seek'](); tick(0.5); events['seek'](); events['playback-restart'](); props['seeking'] = false; tick(0.1)
    check(not props['pause'], 'repeated seeks preserve the original resume intent')

    fixture({ paused = true })
    events['seek'](); events['playback-restart'](); props['seeking'] = false; props['pause'] = false
    events['seek'](); events['playback-restart'](); tick(0.1)
    check(not props['pause'], 'explicit resume followed immediately by seek overrides an old paused guard')

    fixture()
    events['seek'](); tick(31)
    check(props['pause'] and last_osd ~= nil and last_osd:find('too long', 1, true) ~= nil, 'timeout remains paused and explains how to resume')

    fixture()
    events['seek'](); props['pause'] = false; tick(0.1); events['playback-restart'](); tick(0.1)
    check(not props['pause'], 'manual resume cancels the guard')

    fixture()
    events['seek'](); events['end-file'](); props['pause'] = true; events['playback-restart'](); tick(40)
    check(props['pause'], 'old file events cannot resume a new paused file')

    fixture({ video = false })
    events['seek'](); check(not props['pause'], 'audio-only has no video wait')

    fixture({ enabled = false })
    events['seek'](); check(not props['pause'], 'user can disable the guard')

    bindings['F4'](); bindings['MBTN_RIGHT']()
    check(#commands == 2 and commands[1][1] == 'script-message' and commands[1][2] == 'lowtube-settings', 'both in-player settings shortcuts send the IPC event')

    -- Diagnostics checks
    fixture()
    props['time-pos'] = 12.5; props['path'] = 'PRIVATE'; props['hwdec-current'] = 'dxva2-copy'
    events['file-loaded'](); tick(2); check(#commands == 0, 'diagnostics disabled by default')
    payload = { debug = true, safe_seek = true, language = 'en', audio = '', url = 'https://example.invalid', options = {} }
    messages['lowtube-load']('{}'); events['file-loaded']()
    check(commands[#commands][2] == 'lowtube-debug', 'diagnostic payload sent to IPC')
    check(diagnostic_values['time-pos'] == 12.5 and diagnostic_values['hwdec-current'] == 'dxva2-copy', 'diagnostics include playback position and actual decoder')
    check(diagnostic_values['path'] == nil, 'diagnostics exclude media path')
    bindings['F8'](); check(commands[#commands - 1][2] == 'lowtube-debug-mark', 'F8 emits distinct user marker')
    events['end-file'](); local cnt = #commands; tick(2); check(#commands == cnt, 'diagnostic sampling stops while idle')

    -- Hiding the OSC under the quick menu stays silent, and a file that ends without the menu leaves the OSC alone
    local function visibility_commands()
        local found = {}
        for _, c in ipairs(commands) do if c[3] == 'osc-visibility' then found[#found + 1] = table.concat(c, ' ', 4) end end
        return table.concat(found, ',')
    end
    fixture()
    events['end-file'](); events['shutdown']()
    check(visibility_commands() == '', 'end of a file with the menu closed does not touch OSC visibility')
    messages['lowtube-menu-toggle'](); messages['lowtube-menu-toggle']()
    check(visibility_commands() == 'never no-osd,auto no-osd', 'opening and closing the menu switches the OSC without an on-screen message')
    messages['lowtube-menu-toggle'](); events['end-file']()
    check(visibility_commands() == 'never no-osd,auto no-osd,never no-osd,auto no-osd' and overlay_text == nil, 'end of a file closes an open menu and restores the OSC')

    -- Quick menu checks
    fixture()
    messages['lowtube-menu-toggle']()
    check(overlay_text ~= nil and overlay_text:find('Resolution', 1, true) ~= nil and overlay_text:find('Advanced settings', 1, true) ~= nil, 'quick menu renders required settings')
    bindings['ENTER'](); check(overlay_text:find('2160p', 1, true) ~= nil, 'resolution submenu contains 4K')
    bindings['ENTER'](); check(commands[#commands][2] == 'lowtube-quick' and commands[#commands][3] == 'height' and commands[#commands][4] == '144', 'resolution choice emits a validated host request')
    cnt = #commands; bindings['ENTER'](); check(#commands == cnt, 'busy menu suppresses duplicate changes')
    payload = { height = 144, h264 = false, fps = false, language = 'uk', busy = false }; messages['lowtube-menu-state']('{}')
    bindings['F4'](); check(commands[#commands][2] == 'lowtube-settings' and overlay_text == nil, 'F4 closes quick menu and opens advanced settings')
    messages['lowtube-menu-toggle'](); bindings['MBTN_RIGHT'](); check(commands[#commands][2] == 'lowtube-settings', 'right click opens advanced settings from menu')
    messages['lowtube-menu-toggle'](); bindings['ESC'](); check(overlay_text == nil and not timers[#timers].active, 'closing menu removes overlay and stops redraw timer')
    bindings['N'](); check(commands[#commands][2] == 'lowtube-next-request', 'N requests the next queued video through the host')

    -- Next chapter never stops the file from the last chapter
    fixture()
    props['chapters'] = 3; props['chapter'] = 1
    for _, key in ipairs({ 'PGUP', '@' }) do
        bindings[key]()
        check(table.concat(commands[#commands], ' ') == 'osd-auto add chapter 1', key .. ' moves to the next chapter')
    end
    messages['lowtube-next-chapter']()
    check(table.concat(commands[#commands], ' ') == 'osd-msg add chapter 1', 'OSC next chapter moves to the next chapter')
    props['chapter'] = 2
    for _, press in ipairs({ bindings['PGUP'], bindings['@'], messages['lowtube-next-chapter'] }) do
        cnt = #commands; press()
        check(#commands == cnt + 1 and commands[#commands][2] == 'lowtube-next-request', 'next chapter in the last chapter requests the next video')
    end

    -- Resume telemetry & external audio hook checks
    fixture()
    props['time-pos'] = 123; props['duration'] = 600; props['path'] = 'PRIVATE_STREAM_URL'; props['audio-files'] = { 'audio-previous' }
    payload = { session = 'session-a', debug = false, safe_seek = true, language = 'en', audio = 'audio-current', url = 'PRIVATE_STREAM_URL', options = {} }
    messages['lowtube-load']('{}')
    check(props['file-local-options/audio-files'] == nil, 'replacement waits for the load hook before attaching audio')
    hooks['on_load'](); events['file-loaded']()
    check(props['audio-files'][1] == 'audio-previous' and props['file-local-options/audio-files'][1] == 'audio-current', 'load hook attaches the external audio per file')
    check(commands[#commands][2] == 'lowtube-progress' and diagnostic_values['session'] == 'session-a', 'progress is tied to a playback session')
    check(diagnostic_values['path'] == nil and diagnostic_values['url'] == nil, 'progress omits stream URLs')
    local start_cnt = #commands; tick(1); check(#commands == start_cnt, 'hidden status does not emit a sample each second')
    for _ = 1, 4 do tick(1) end
    check(#commands == start_cnt + 1, 'hidden status sends a five-second checkpoint')
    messages['lowtube-status-visible']('yes'); start_cnt = #commands; tick(1)
    check(#commands == start_cnt + 1, 'open status screen enables one-second sampling')
    props['time-pos'] = 200; bindings['q']()
    check(diagnostic_values['time-pos'] == 200, 'closing video sends a final position before stop')
    events['end-file'](); start_cnt = #commands; tick(20)
    check(#commands == start_cnt, 'idle player sends no playback samples')
    payload['session'] = 'session-b'; messages['lowtube-load']('{}'); start_cnt = #commands; tick(5)
    check(#commands == start_cnt, 'replacement waits for file-loaded before sampling')
    props['time-pos'] = 0; events['file-loaded']()
    check(diagnostic_values['session'] == 'session-b' and diagnostic_values['time-pos'] == 0, 'new file starts with fresh session and position')

    -- Native playlist prefetch, cancellation, and transition ownership
    fixture()
    props['time-pos'] = 580; props['duration'] = 600; props['path'] = 'stream-a'; props['volume'] = 37; props['speed'] = 1.25; props['pause'] = false
    payload = { session = 'a', debug = false, safe_seek = true, language = 'en', audio = 'audio-a', url = 'stream-a', options = {} }
    messages['lowtube-load']('{}'); hooks['on_load'](); events['file-loaded']()
    local next_item = { owner = 'a', session = 'b', audio = 'audio-b', url = 'stream-b', cache_mib = 64, back_mib = 4, options = { vid = 'auto' } }
    payload = next_item; messages['lowtube-stage']('{}')
    check(native_command['flags'] == 'append' and native_command['url'] == 'stream-b', 'prefetch appends exactly the requested next video')
    check(props['prefetch-playlist'] == true, 'native prefetch is enabled near the end')
    check(props['file-local-options/audio-files'][1] == 'audio-a', 'staging never replaces currently playing audio')
    check(commands[#commands][2] == 'lowtube-stage-ready' and commands[#commands][3] == 'b', 'stage acknowledgement identifies the exact request')
    hooks['on_unload'](); events['end-file'](); props['path'] = 'stream-b'; hooks['on_load']()
    check(commands[#commands][2] == 'lowtube-next-start' and commands[#commands][3] == 'b', 'transition announces new session before playback samples')
    check(props['file-local-options/audio-files'][1] == 'audio-b', 'next video receives its own audio stream')
    check(props['volume'] == 37 and props['file-local-options/volume'] == nil and props['file-local-options/speed'] == 1.25 and props['file-local-options/pause'] == false, 'transition preserves current controls across file-local option resets')
    check(props['prefetch-playlist'] == false, 'transition does not prefetch an unrequested third video')
    props['time-pos'] = 0; events['file-loaded']()
    check(props['demuxer-max-bytes'] == 64 * 1024 * 1024 and props['demuxer-max-back-bytes'] == 4 * 1024 * 1024, 'new active video restores the user buffer limits')
    check(diagnostic_values['session'] == 'b', 'next video progress belongs to the new session')
    start_cnt = #commands; props['playlist-count'] = 2; events['file-loaded']()
    local cleared = 0
    for i = start_cnt + 1, #commands do if commands[i][1] == 'playlist-clear' then cleared = cleared + 1 end end
    check(cleared == 1, 'finished video leaves the native playlist, so nothing can reopen it under the new session')
    start_cnt = #commands; props['playlist-count'] = 1; events['file-loaded']()
    cleared = 0
    for i = start_cnt + 1, #commands do if commands[i][1] == 'playlist-clear' then cleared = cleared + 1 end end
    check(cleared == 0, 'a single playlist entry needs no cleanup')
    messages['lowtube-cancel-next']('b')
    check(commands[#commands][2] == 'lowtube-next-cancelled', 'late cancellation acknowledges without stopping current video')
    next_item['owner'] = 'wrong'; next_item['session'] = 'stale'; payload = next_item; messages['lowtube-stage']('{}')
    check(commands[#commands][2] == 'lowtube-stage-error' and props['prefetch-playlist'] == false, 'stale owner cannot queue a stream')
    next_item['owner'] = 'b'; next_item['session'] = 'c'; next_item['url'] = 'stream-c'; payload = next_item; messages['lowtube-stage']('{}')
    messages['lowtube-cancel-next']('unrelated')
    check(props['prefetch-playlist'] == true, 'unrelated cancellation does not discard another request')
    messages['lowtube-cancel-next']('c')
    check(props['prefetch-playlist'] == false and commands[#commands - 1][1] == 'playlist-clear', 'matching cancellation removes queued native entry')
    start_cnt = #commands; props['path'] = 'stream-c'; hooks['on_load'](); check(#commands == start_cnt, 'cancelled entry cannot adopt a new host session')
    next_item['session'] = 'd'; payload = next_item; messages['lowtube-stage']('{}'); bindings['q']()
    check(props['prefetch-playlist'] == false, 'user Stop cancels native prefetch')

    -- The final position leaves before mpv reports end-file, so a seek to the end is not an early EOF
    fixture()
    props['time-pos'] = 59; props['duration'] = 120; props['path'] = 'stream-end'; props['pause'] = false
    payload = { session = 'end-a', debug = false, safe_seek = true, language = 'en', audio = '', url = 'stream-end', options = {} }
    messages['lowtube-load']('{}'); hooks['on_load'](); events['file-loaded']()
    start_cnt = #commands
    events['seek'](); props['time-pos'] = 120; hooks['on_unload']()
    check(#commands == start_cnt + 1 and commands[#commands][2] == 'lowtube-progress' and diagnostic_values['time-pos'] == 120,
        'final position after a seek to the end is sent before end-file')
    check(diagnostic_values['ending'] == true and diagnostic_values['pause'] == false, 'final sample is marked and does not report the seek guard as a user pause')
    props['time-pos'] = nil; events['end-file']()
    check(diagnostic_values['time-pos'] == 120, 'end-file repeats the final position instead of the one before the seek')

    -- mpv's built-in Ctrl+R reopens the same entry: no host load, same session
    fixture()
    props['time-pos'] = 20; props['duration'] = 60; props['path'] = 'stream-reopen'; props['pause'] = false
    payload = { session = 'reopen-a', debug = false, safe_seek = true, language = 'en', audio = '', url = 'stream-reopen', options = {} }
    messages['lowtube-load']('{}'); hooks['on_load'](); events['file-loaded']()
    hooks['on_unload'](); props['time-pos'] = nil; events['end-file']()
    check(diagnostic_values['time-pos'] == 20 and diagnostic_values['ending'] == true, 'reopening the same file reports the position it was left at')
    hooks['on_load'](); props['time-pos'] = 21; events['file-loaded']()
    check(diagnostic_values['time-pos'] == 21 and diagnostic_values['ending'] == nil and diagnostic_values['session'] == 'reopen-a', 'the reopened file reports new positions')
    props['time-pos'] = 59; hooks['on_unload'](); props['time-pos'] = nil; events['end-file']()
    check(diagnostic_values['time-pos'] == 59 and diagnostic_values['ending'] == true, 'the end of the reopened file is not an early EOF')

    -- Sub-pixel rounding edge correction
    fixture()
    props['osd-dimensions'] = { w = 800, h = 450, mt = 1 }
    events['file-loaded']()
    check(props['video-zoom'] > 0 and props['video-zoom'] < 0.01, 'normal window crops only the renderer rounding edge')
    props['fullscreen'] = true; observers['fullscreen']()
    check(props['video-zoom'] == 0, 'fullscreen restores normal uncropped scaling')
    props['fullscreen'] = false; props['osd-dimensions']['mt'] = 60; observers['fullscreen']()
    check(props['video-zoom'] == 0, 'genuine aspect bars remain outside the rounding correction')
    props['video-zoom'] = 0.25; props['osd-dimensions']['mt'] = 1; observers['osd-dimensions']()
    check(props['video-zoom'] == 0.25, 'edge correction respects explicit zoom')

    -- fMP4 backward-seek reload guard
    fixture()
    props['file-format'] = 'mov,mp4,m4a,3gp,3g2,mj2'; props['duration'] = 242; props['speed'] = 1.25; props['pause'] = false
    payload = { session = 'fmp4-a', debug = false, safe_seek = true, language = 'en', audio = 'audio-a', url = 'stream-a', options = { start = '230.2', pause = 'no', speed = '1' } }
    messages['lowtube-load']('{}'); hooks['on_load'](); events['file-loaded']()
    native_command = nil; local cmd_before = #commands
    props['time-pos'] = 1.0; events['seek'](); settle()
    check(native_command ~= nil and native_command['flags'] == 'replace' and native_command['url'] == 'stream-a', 'fMP4 backward seek before start triggers in-place loadfile replace')
    start_cnt = #commands; hooks['on_unload'](); check(#commands == start_cnt, 'in-place seek reload is not reported as the end of playback')
    check(native_command['options']['start'] == '1.000' and native_command['options']['pause'] == 'no' and native_command['options']['speed'] == '1.25', 'reload preserves target, pause and speed')
    local notified = false
    for i = cmd_before + 1, #commands do
        if commands[i][1] == 'script-message' and commands[i][2] == 'lowtube-seek-reload' and commands[i][3] == 'fmp4-a' then
            notified = true; break
        end
    end
    check(notified, 'reload notifies host before loadfile')
    check(commands[cmd_before + 1][2] == 'lowtube-progress' and diagnostic_values['time-pos'] == 1.0 and diagnostic_values['session'] == 'fmp4-a',
        'reload reports the target position first, so a failed reload is recovered there')
    events['end-file'](); props['path'] = 'stream-a'; hooks['on_load']()
    check(props['file-local-options/audio-files'][1] == 'audio-a', 'reload re-attaches external audio on load hook')
    native_command = nil; props['time-pos'] = 0.0; events['seek']()
    check(native_command == nil, 'startup seek before file-loaded never loops or queues spurious seek')
    props['time-pos'] = 1.0; events['file-loaded']()
    native_command = nil; props['time-pos'] = 5.0; events['seek']()
    check(native_command == nil, 'subsequent seek within >= min_parsed_pos does not reload')

    -- Rapid seek coalescing during active reload
    fixture()
    props['file-format'] = 'mov,mp4,m4a,3gp,3g2,mj2'; props['duration'] = 242; props['speed'] = 1; props['pause'] = false
    payload = { session = 'fmp4-b', debug = false, safe_seek = true, language = 'en', audio = '', url = 'stream-a', options = { start = '230.2' } }
    messages['lowtube-load']('{}'); hooks['on_load'](); events['file-loaded']()
    props['time-pos'] = 80.0; events['seek'](); settle()
    native_command = nil
    payload = { owner = 'fmp4-b', session = 'fmp4-next', audio = '', url = 'stream-b', cache_mib = 64, back_mib = 4, options = {} }
    messages['lowtube-stage']('{}')
    check(native_command == nil and commands[#commands][2] == 'lowtube-stage-error', 'nothing is staged while a reload that the host answers by dropping it is running')
    props['time-pos'] = 40.0; events['seek']()
    check(native_command == nil, 'rapid second seek during active reload does not spawn concurrent loadfile')
    check(diagnostic_values['time-pos'] == 40.0, 'coalesced target is reported before the reload that may fail')
    events['end-file'](); hooks['on_load'](); props['time-pos'] = 80.0; events['file-loaded']()
    check(diagnostic_values['time-pos'] == 40.0, 'second reload reports its own target, not the position of the first one')
    check(native_command ~= nil and native_command['options']['start'] == '40.000', 'coalesced earlier target executes cleanly after file-loaded')

    -- A jump over unread fragments leaves a gap that FFmpeg cannot fill, so a seek back before it reopens the stream
    local function gap_fixture(start, audio, vid)
        fixture()
        props['file-format'] = 'mov,mp4,m4a,3gp,3g2,mj2'; props['duration'] = 1200; props['pause'] = false; props['path'] = 'stream-a'
        payload = { session = 'gap', debug = false, safe_seek = true, language = 'en', audio = audio, url = 'stream-a', options = { start = tostring(start), vid = vid } }
        messages['lowtube-load']('{}'); hooks['on_load'](); props['time-pos'] = start; events['file-loaded']()
        native_command = nil
    end
    local function loaded(...) -- One timer tick with the given {start, end} ranges in the cache.
        local ranges = {}
        for i, r in ipairs({ ... }) do ranges[i] = { start = r[1], ['end'] = r[2] } end
        props['demuxer-cache-state'] = { ['seekable-ranges'] = ranges }
        tick(1)
    end
    local function seek(target) native_command = nil; props['time-pos'] = target; events['seek'](); settle(); return native_command and native_command['options']['start'] end
    gap_fixture(0, 'audio-a', 'auto'); loaded({ 0, 30 })
    check(seek(600) == nil, 'fMP4 forward seek is a normal mpv seek')
    loaded({ 600, 640 }, { 0, 30 })
    check(seek(620) == nil, 'fMP4 backward seek inside the last loaded part is a normal mpv seek')
    check(seek(200) == '200.000' and diagnostic_values['time-pos'] == 200, 'fMP4 backward seek into a part that was skipped reopens the stream there')
    events['end-file'](); hooks['on_load'](); events['file-loaded'](); loaded({ 200, 230 })
    check(seek(210) == nil, 'the reopened stream seeks normally')
    gap_fixture(0, 'audio-a', 'auto'); loaded({ 0, 30 }); seek(600); loaded({ 600, 640 }, { 0, 30 })
    check(seek(20) == '20.000', 'cached fragments before a skipped part are not played into the gap')
    gap_fixture(0, 'audio-a', 'auto'); loaded({ 0, 30 }); seek(600)
    props['demuxer-cache-state'] = { ['seekable-ranges'] = { { start = 600, ['end'] = 602 }, { start = 0, ['end'] = 30 } } }
    check(seek(200) == '200.000', 'a quick second seek does not miss the skipped part')
    gap_fixture(0, 'audio-a', 'auto')
    for at = 0, 600, 20 do loaded({ math.max(0, at - 15), at + 30 }) end
    check(seek(100) == nil, 'fMP4 backward seek into a watched part that left the cache is a normal mpv seek')
    loaded({ 100, 130 }, { 585, 630 })
    check(seek(50) == nil, 'another seek back in the watched part stays a normal mpv seek')
    gap_fixture(0, '', 'no'); loaded({ 0, 30 }); seek(600); loaded({ 600, 640 })
    check(seek(200) == '200.000', 'audio playback reopens the stream for a skipped part too')
    gap_fixture(0, '', 'auto'); loaded({ 0, 30 }); seek(600); loaded({ 600, 640 })
    check(seek(200) == nil, 'a single file with picture and sound keeps normal mpv seeks')
    gap_fixture(0, 'audio-a', 'auto'); loaded({ 0, 30 }); seek(900)
    check(seek(600) == '600.000', 'a seek back before the first packet of a jump arrives reopens the stream')
    gap_fixture(0, 'audio-a', 'auto'); loaded({ 0, 30 }); seek(600); loaded({ 597, 640 }, { 0, 30 })
    check(seek(598) == nil and seek(596) == '596.000', 'the loaded part begins at its first picture, not at the chosen time')
    for _, codec in ipairs({ 'aac', 'opus' }) do
        gap_fixture(0, 'audio-a', 'auto'); props['file-format'] = 'mkv'; props['current-tracks/audio/codec'] = codec
        loaded({ 0, 30 }); seek(600); loaded({ 600, 640 })
        check(seek(200) == (codec == 'aac' and '200.000' or nil), 'WebM video with ' .. codec .. ' sound ' .. (codec == 'aac' and 'reopens the stream for a skipped part' or 'keeps normal mpv seeks'))
    end

    -- mpv refuses seeks while a stream opens, so repeated keys and a dragged seek bar must end first
    for _, user_paused in ipairs({ false, true }) do
        gap_fixture(0, 'audio-a', 'auto'); props['pause'] = user_paused
        loaded({ 0, 30 }); seek(600); events['playback-restart'](); props['seeking'] = false; tick(0.1); loaded({ 600, 640 })
        native_command = nil
        for _, at in ipairs({ 595, 585, 575 }) do props['time-pos'] = at; events['seek'](); loaded({ at, 640 }) end
        props['time-pos'] = 580; events['seek']()
        check(native_command == nil and props['pause'] == true, 'repeated seeks back do not reopen the stream before they end')
        props['time-pos'] = 640; messages['lowtube-status-visible']('yes')
        check(diagnostic_values['time-pos'] == 580 and diagnostic_values['pause-intent'] == user_paused, 'meanwhile the host gets the chosen position')
        settle()
        check(native_command['options']['start'] == '580.000' and native_command['options']['pause'] == (user_paused and 'yes' or 'no'), 'the stream is reopened once, at the last chosen position')
    end
    gap_fixture(500, 'audio-a', 'auto'); native_command = nil; props['time-pos'] = 100; events['seek'](); events['end-file'](); settle()
    check(native_command == nil, 'a file that ends first is not reopened')

    -- WebM container never triggers reload guard
    fixture()
    props['file-format'] = 'matroska,webm'; props['duration'] = 242; props['pause'] = false
    payload = { session = 'webm-a', debug = false, safe_seek = true, language = 'en', audio = '', url = 'stream-w', options = { start = '230.2' } }
    messages['lowtube-load']('{}'); hooks['on_load'](); events['file-loaded']()
    native_command = nil; props['time-pos'] = 1.0; events['seek'](); settle()
    check(native_command == nil, 'WebM backward seek uses normal mpv seek without reload')

    -- fMP4 backward seek while safe_seek guard temporarily holds pause=true (guard.resume=true) must preserve pause=no
    fixture()
    props['file-format'] = 'mov,mp4,m4a,3gp,3g2,mj2'; props['duration'] = 242; props['pause'] = false; props['seeking'] = true
    payload = { session = 'fmp4-guard', debug = false, safe_seek = true, language = 'en', audio = 'audio-a', url = 'stream-a', options = { start = '230.2', pause = 'no' } }
    messages['lowtube-load']('{}'); hooks['on_load'](); events['file-loaded']()
    props['time-pos'] = 231.0; events['seek']()
    check(props['pause'] == true, 'forward seek engages temporary safe_seek pause')
    native_command = nil; props['time-pos'] = 1.0; events['seek'](); settle()
    check(native_command ~= nil and native_command['options']['pause'] == 'no', 'fMP4 backward seek during active safe_seek guard preserves playing intent (pause=no)')

    -- A second seek or the periodic sample can come after the guard is dropped and before the old file ends
    for _, user_paused in ipairs({ false, true }) do
        local kind = user_paused and 'user pause' or 'playing state'
        fixture({ paused = user_paused })
        props['file-format'] = 'mov,mp4,m4a,3gp,3g2,mj2'; props['duration'] = 242
        payload = { session = 'fmp4-c', debug = false, safe_seek = true, language = 'en', audio = '', url = 'stream-a', options = { start = '50' } }
        messages['lowtube-load']('{}'); hooks['on_load'](); events['file-loaded']()
        props['time-pos'] = 60; events['seek'](); props['time-pos'] = 35; events['seek'](); settle()
        props['time-pos'] = 10; events['seek']()
        check(diagnostic_values['time-pos'] == 10 and diagnostic_values['pause-intent'] == user_paused, 'a second seek during a reload reports the ' .. kind)
        messages['lowtube-status-visible']('yes')
        check(diagnostic_values['pause-intent'] == user_paused, 'a periodic sample during a reload reports the ' .. kind)
        events['end-file'](); hooks['on_load'](); props['pause'] = not user_paused; props['time-pos'] = 35; events['file-loaded']()
        check(native_command['options']['pause'] == (user_paused and 'no' or 'yes'), 'the remembered ' .. kind .. ' ends with the old file')
    end
    fixture()
    props['file-format'] = 'mov,mp4,m4a,3gp,3g2,mj2'; props['duration'] = 242
    payload = { session = 'fmp4-d', debug = false, safe_seek = true, language = 'en', audio = '', url = 'stream-a', options = { start = '50' } }
    messages['lowtube-load']('{}'); hooks['on_load'](); events['file-loaded']()
    local command_native = mp.command_native
    mp.command_native = function() return nil, 'refused' end
    props['time-pos'] = 10; events['seek'](); settle(); mp.command_native = command_native
    check(props['pause'] == false, 'a reload that mpv refuses leaves the video playing')
    props['pause'] = true; messages['lowtube-status-visible']('yes')
    check(diagnostic_values['pause-intent'] == true, 'a reload that mpv refuses does not hide a later user pause')

    -- The equalizer changed during playback survives a reload and a prepared transition
    fixture()
    props['file-format'] = 'mov,mp4,m4a,3gp,3g2,mj2'; props['duration'] = 242; props['pause'] = false
    payload = { session = 'live-a', debug = false, safe_seek = true, language = 'en', audio = '', url = 'stream-a', options = { start = '60', af = '', hwdec = 'no' } }
    messages['lowtube-load']('{}'); hooks['on_load'](); events['file-loaded']()
    payload = { owner = 'live-a', session = 'live-b', audio = '', url = 'stream-b', cache_mib = 64, back_mib = 4, options = { af = '' } }
    messages['lowtube-stage']('{}')
    props['ontop'] = true; props['border'] = false; props['af'] = '@lowtube_equalizer:lavfi=[volume=6dB]'
    hooks['on_unload'](); events['end-file'](); props['path'] = 'stream-b'; hooks['on_load']()
    check(props['file-local-options/af'] == '@lowtube_equalizer:lavfi=[volume=6dB]', 'prepared next video keeps the equalizer changed after staging')
    check(props['file-local-options/ontop'] == nil and props['file-local-options/border'] == nil, 'a prepared transition leaves the window controls to mpv')
    payload = { session = 'live-c', debug = false, safe_seek = true, language = 'en', audio = '', url = 'stream-c', options = { start = '60', af = '', hwdec = 'no' } }
    messages['lowtube-load']('{}'); props['path'] = 'stream-c'; hooks['on_load'](); events['file-loaded']()
    native_command = nil; props['time-pos'] = 20; events['seek'](); settle()
    check(native_command['options']['af'] == '@lowtube_equalizer:lavfi=[volume=6dB]', 'fMP4 backward-seek reload keeps the current equalizer')
    check(native_command['options']['ontop'] == nil and native_command['options']['border'] == nil, 'a backward-seek reload leaves the window controls to mpv')
    check(native_command['options']['hwdec'] == 'no', 'fMP4 backward-seek reload keeps the other load options')

    -- The seek guard's own pause is never reported or carried over as a user pause
    for _, user_paused in ipairs({ false, true }) do
        local kind = user_paused and 'user pause' or 'playing state'
        fixture({ paused = user_paused })
        props['time-pos'] = 100; props['duration'] = 600; props['path'] = 'stream-a'
        payload = { session = 'hold-a', debug = false, safe_seek = true, language = 'en', audio = '', url = 'stream-a', options = {} }
        messages['lowtube-load']('{}'); hooks['on_load'](); events['file-loaded']()
        payload = { owner = 'hold-a', session = 'hold-b', audio = '', url = 'stream-b', cache_mib = 64, back_mib = 4, options = {} }
        messages['lowtube-stage']('{}')
        events['seek'](); messages['lowtube-status-visible']('yes')
        check(diagnostic_values['pause'] == true and diagnostic_values['pause-intent'] == user_paused, 'progress during a seek keeps the raw pause and reports the ' .. kind)
        check(props['user-data/lowtube-seek-hold'] == not user_paused, 'the host can tell a held seek from the ' .. kind)
        hooks['on_unload'](); events['end-file']()
        check(diagnostic_values['pause-intent'] == user_paused, 'a stream that fails during a seek ends with the ' .. kind)
        check(props['user-data/lowtube-seek-hold'] == false, 'the end of the file releases the seek hold')
        props['path'] = 'stream-b'; hooks['on_load']()
        check(props['file-local-options/pause'] == user_paused, 'next video opened during a seek keeps the ' .. kind)
    end
    fixture()
    events['seek'](); tick(31)
    check(props['pause'] and props['user-data/lowtube-seek-hold'] == false, 'a seek that timed out is reported as paused')

    print('TOTAL: ' .. n .. ' Lua checks passed including fMP4 backward-seek reload guard')

    -- chapters-file isolation and cleanup on load / stage / reload / next entry without chapters
    fixture()
    props['path'] = 'stream-ch-1'
    payload = { session = 'ch-1', debug = false, safe_seek = true, language = 'en', audio = '', chapters_file = 'C:/tmp/chapters-a.ffmeta', url = 'stream-ch-1', options = { start = '0' } }
    messages['lowtube-load']('{}'); hooks['on_load'](); events['file-loaded']()
    check(props['file-local-options/chapters-file'] == 'C:/tmp/chapters-a.ffmeta', 'load hook attaches chapters-file per file')
    local no_ch_next = { session = 'ch-2', owner = 'ch-1', url = 'stream-ch-2', audio = '', chapters_file = '', options = { start = '0' }, cache_mib = 16, back_mib = 0 }
    payload = no_ch_next; messages['lowtube-stage']('{}')
    check(props['file-local-options/chapters-file'] == 'C:/tmp/chapters-a.ffmeta', 'staging next video without chapters does not clear current chapters')
    props['path'] = 'stream-ch-2'; hooks['on_load'](); events['file-loaded']()
    check(props['file-local-options/chapters-file'] == '', 'next video without chapters clears file-local chapters-file')
    props['path'] = 'stream-ch-3'
    payload = { session = 'ch-3', debug = false, safe_seek = true, language = 'en', audio = '', chapters_file = '', url = 'stream-ch-3', options = { start = '0' } }
    messages['lowtube-load']('{}'); hooks['on_load'](); events['file-loaded']()
    check(props['file-local-options/chapters-file'] == '', 'replacement load without chapters clears file-local chapters-file')

    -- Subtitles file-local isolation, live switching, reload preservation, and gear menu
    fixture()
    props['path'] = 'stream-sub-1'
    payload = { session = 'sub-1', debug = false, safe_seek = true, language = 'en', audio = '', subtitle = 'https://www.youtube.com/api/timedtext?v=1&lang=en&fmt=vtt', url = 'stream-sub-1', options = { start = '0' } }
    messages['lowtube-load']('{}'); hooks['on_load'](); events['file-loaded']()
    check(props['file-local-options/sub-files'][1] == 'https://www.youtube.com/api/timedtext?v=1&lang=en&fmt=vtt' and props['file-local-options/sub-auto'] == 'no' and props['file-local-options/sid'] == 'auto' and props['file-local-options/sub-visibility'] == true, 'load hook attaches file-local subtitle and disables sub-auto')

    local sub_next_none = { session = 'sub-2', owner = 'sub-1', url = 'stream-sub-2', audio = '', subtitle = '', options = { start = '0' }, cache_mib = 16, back_mib = 0 }
    payload = sub_next_none; messages['lowtube-stage']('{}')
    check(props['file-local-options/sub-files'][1] == 'https://www.youtube.com/api/timedtext?v=1&lang=en&fmt=vtt', 'staging next video without subtitles does not clear current subtitles')
    props['path'] = 'stream-sub-2'; hooks['on_load'](); events['file-loaded']()
    check(#props['file-local-options/sub-files'] == 0 and props['file-local-options/sid'] == 'no' and props['file-local-options/sub-visibility'] == false, 'next video without subtitles clears file-local sub-files and disables sid')

    props['path'] = 'stream-sub-3'
    payload = { session = 'sub-3', debug = false, safe_seek = true, language = 'en', audio = '', subtitle = 'https://www.youtube.com/api/timedtext?v=3&lang=uk&fmt=vtt', url = 'stream-sub-3', options = { start = '0' } }
    messages['lowtube-load']('{}'); hooks['on_load'](); events['file-loaded']()
    props['track-list'] = { { id = 1, type = 'video', external = false }, { id = 2, type = 'sub', external = true }, { id = 3, type = 'sub', external = false } }
    -- Stale session ignored
    local before_sub_cmds = #commands
    payload = { session = 'wrong', subtitle = 'https://www.youtube.com/api/timedtext?v=3&lang=en&fmt=vtt', label = 'English', lang = 'en' }
    messages['lowtube-subtitle']('{}')
    check(#commands == before_sub_cmds, 'lowtube-subtitle ignores mismatched session')
    -- Valid live switch removes only external sub track and adds new track
    payload = { session = 'sub-3', subtitle = 'https://www.youtube.com/api/timedtext?v=3&lang=de&fmt=vtt', label = 'German', lang = 'de' }
    messages['lowtube-subtitle']('{}')
    local saw_remove, saw_add = false, false
    for i = before_sub_cmds + 1, #commands do
        if commands[i][1] == 'sub-remove' and commands[i][2] == 2 then saw_remove = true end
        if commands[i][1] == 'sub-add' and commands[i][2] == 'https://www.youtube.com/api/timedtext?v=3&lang=de&fmt=vtt' and commands[i][3] == 'select' then saw_add = true end
    end
    check(saw_remove and saw_add and props['file-local-options/sub-files'][1] == 'https://www.youtube.com/api/timedtext?v=3&lang=de&fmt=vtt' and props['file-local-options/sub-visibility'] == true, 'lowtube-subtitle swaps external sub track live without reloading video')
    -- Turning off clears sub-files and hides subtitles
    payload = { session = 'sub-3', subtitle = '', label = '', lang = '' }
    messages['lowtube-subtitle']('{}')
    check(#props['file-local-options/sub-files'] == 0 and props['file-local-options/sid'] == 'no' and props['file-local-options/sub-visibility'] == false, 'lowtube-subtitle with empty url turns subtitles off cleanly')

    -- Gear menu: Subtitles always visible, Audio hidden when <=1 track, shown when >1, pagination, ASS escaping, UK/RU
    fixture()
    local many_subs = {}
    for i = 1, 15 do many_subs[i] = { lang = 'l' .. i, label = 'Lang {' .. i .. '}\\x', auto = (i % 2 == 0) } end
    payload = { height = 720, h264 = true, fps = true, language = 'en', busy = false, sub = 'off', sub_active = 'off', sub_tracks = many_subs, audio_lang = 'auto', audio_tracks = { { lang = 'en', label = 'English', def = true } } }
    messages['lowtube-menu-state']('{}')
    messages['lowtube-menu-toggle']()
    check(overlay_text:find('Subtitles', 1, true) ~= nil and overlay_text:find('Audio language', 1, true) == nil, 'gear menu shows Subtitles and hides Audio language with <=1 audio track')
    -- Navigate to Subtitles (row 5: Resolution, H264, FPS, Speed, Subtitles)
    for _ = 1, 4 do bindings['DOWN']() end
    bindings['ENTER']()
    check(overlay_text:find('More…', 1, true) ~= nil and overlay_text:find('{1}', 1, true) == nil, 'subtitle submenu paginates >12 items and escapes ASS braces')
    -- Advance to page 2 (12 items + More… + Back = 14 rows; More… is row 13)
    for _ = 1, 12 do bindings['DOWN']() end
    bindings['ENTER']()
    check(overlay_text:find('Previous…', 1, true) ~= nil and overlay_text:find('Lang  15', 1, true) ~= nil, 'subtitle submenu page 2 shows Previous… and remaining tracks')
    bindings['ESC']()

    -- With >1 audio tracks, Audio language appears and emits lowtube-quick audio_lang
    payload = { height = 720, h264 = true, fps = true, language = 'uk', busy = false, sub = 'off', sub_active = 'off', sub_tracks = {}, audio_lang = 'auto', audio_tracks = { { lang = 'en', label = 'English', def = true }, { lang = 'uk', label = 'Ukrainian', def = false } } }
    messages['lowtube-menu-state']('{}')
    messages['lowtube-menu-toggle']()
    check(overlay_text:find('Субтитри', 1, true) ~= nil and overlay_text:find('Мова аудіо', 1, true) ~= nil, 'UK gear menu localizes Subtitles and Audio language when >1 audio track')
    for _ = 1, 5 do bindings['DOWN']() end
    bindings['ENTER']()
    for _ = 1, 2 do bindings['DOWN']() end
    bindings['ENTER']()
    check(commands[#commands][2] == 'lowtube-quick' and commands[#commands][3] == 'audio_lang' and commands[#commands][4] == 'uk', 'audio language menu choice emits lowtube-quick audio_lang')
    bindings['ESC']()

    -- SponsorBlock auto-skip, single-skip guard, safe_seek OSD deferral, and isolation
    fixture({ enabled = false })
    props['path'] = 'stream-sb-1'; props['pause'] = false; props['seeking'] = false
    payload = { session = 'sb-1', debug = false, safe_seek = false, language = 'en', audio = '', url = 'stream-sb-1', options = { start = '0' } }
    messages['lowtube-load']('{}'); hooks['on_load'](); events['file-loaded']()
    payload = { { s = 10, e = 25.5, c = 'sponsor' }, { s = 40, e = 50, c = 'invalid_cat' }, { s = 50, e = 45, c = 'intro' }, { s = -2, e = 5, c = 'outro' } }
    messages['lowtube-sponsorblock']('{}')
    -- Outside segment: no seek
    local sb_before = #commands
    observers['time-pos']('time-pos', 9.9)
    check(#commands == sb_before, 'SponsorBlock does not seek before segment start')
    -- Paused: no seek
    props['pause'] = true; observers['time-pos']('time-pos', 12.0)
    check(#commands == sb_before, 'SponsorBlock ignores time-pos while paused')
    -- Seeking: no seek
    props['pause'] = false; props['seeking'] = true; observers['time-pos']('time-pos', 12.0)
    check(#commands == sb_before, 'SponsorBlock ignores time-pos while seeking')
    -- Within last 0.25s: no seek
    props['seeking'] = false; observers['time-pos']('time-pos', 25.3)
    check(#commands == sb_before, 'SponsorBlock ignores last 0.25s of segment')
    -- Inside segment: skips exactly once with formatted string target
    last_osd = nil
    observers['time-pos']('time-pos', 12.0)
    check(commands[#commands][1] == 'seek' and commands[#commands][2] == '25.500' and commands[#commands][3] == 'absolute+exact',
        'SponsorBlock seeks to string-formatted segment end using absolute+exact')
    check(last_osd == 'SponsorBlock: skipped sponsor', 'SponsorBlock shows OSD skip notice')
    -- Manual seek-back into already-skipped segment does NOT re-skip
    sb_before = #commands
    observers['time-pos']('time-pos', 15.0)
    check(#commands == sb_before, 'SponsorBlock skips each segment at most once per load')
    -- Invalid category / reversed / negative entries were rejected
    observers['time-pos']('time-pos', 42.0)
    check(#commands == sb_before, 'SponsorBlock Lua handler rejects invalid category and bounds')

    -- Deferred OSD under active safe_seek guard
    fixture({ enabled = true })
    props['path'] = 'stream-sb-guard'; props['pause'] = false; props['seeking'] = false
    payload = { session = 'sb-g', debug = false, safe_seek = true, language = 'en', audio = '', url = 'stream-sb-guard', options = { start = '0' } }
    messages['lowtube-load']('{}'); hooks['on_load'](); events['file-loaded']()
    payload = { { s = 10, e = 20, c = 'intro' } }
    messages['lowtube-sponsorblock']('{}')
    local orig_commandv = mp.commandv
    mp.commandv = function(...)
        orig_commandv(...)
        if select(1, ...) == 'seek' then
            props['seeking'] = true
            events['seek']()
        end
    end
    last_osd = nil
    observers['time-pos']('time-pos', 11.0)
    check(props['pause'] == true, 'SponsorBlock seek engages safe_seek pause cleanly')
    events['playback-restart'](); props['seeking'] = false; tick(0.1)
    check(not props['pause'] and last_osd == 'SponsorBlock: skipped intro',
        'SponsorBlock deferred OSD displays after safe_seek guard finishes')
    mp.commandv = orig_commandv

    -- Real mpv delivers the seek event after the time-pos observer has returned
    fixture({ enabled = true })
    props['path'] = 'stream-sb-late'; props['pause'] = false; props['seeking'] = false
    payload = { session = 'sb-l', debug = false, safe_seek = true, language = 'en', audio = '', url = 'stream-sb-late', options = { start = '0' } }
    messages['lowtube-load']('{}'); hooks['on_load'](); events['file-loaded']()
    payload = { { s = 10, e = 20, c = 'sponsor' } }
    messages['lowtube-sponsorblock']('{}')
    observers['time-pos']('time-pos', 11.0); events['seek']()
    events['playback-restart'](); props['seeking'] = false; tick(0.1)
    check(not props['pause'] and last_osd == 'SponsorBlock: skipped sponsor', 'SponsorBlock notice survives a seek guard that starts after the skip command')
    -- Audio-only or unsafe seeking has no guard, so the notice is immediate
    props['current-tracks/video'] = nil; last_osd = nil
    messages['lowtube-sponsorblock']('{}'); observers['time-pos']('time-pos', 11.0)
    check(last_osd == 'SponsorBlock: skipped sponsor', 'SponsorBlock notice is immediate when no seek guard will start')

    -- fMP4 backward-seek reload preserves sponsor_segments and sponsor_skipped while seek_reload_active == true
    fixture({ enabled = false })
    props['file-format'] = 'mov,mp4,m4a,3gp,3g2,mj2'; props['duration'] = 300; props['pause'] = false; props['seeking'] = false
    payload = { session = 'sb-fmp4', debug = false, safe_seek = false, language = 'en', audio = '', url = 'stream-sb-fmp4', options = { start = '100.0', pause = 'no' } }
    messages['lowtube-load']('{}'); hooks['on_load'](); events['file-loaded']()
    payload = { { s = 10, e = 20, c = 'sponsor' }, { s = 110, e = 120, c = 'outro' } }
    messages['lowtube-sponsorblock']('{}')
    -- Skip segment 2 before reload
    observers['time-pos']('time-pos', 112.0)
    check(commands[#commands][1] == 'seek' and commands[#commands][2] == '120.000', 'pre-reload segment 2 skipped')
    -- Trigger fMP4 backward-seek reload (sets seek_reload_active = true)
    props['time-pos'] = 5.0; events['seek'](); settle()
    events['end-file'](); props['path'] = 'stream-sb-fmp4'; props['pause'] = native_command['options']['pause'] == 'yes'; hooks['on_load'](); events['file-loaded']()
    -- Segment 1 must still be active and skip after reload
    sb_before = #commands
    observers['time-pos']('time-pos', 12.0)
    check(#commands == sb_before + 1 and commands[#commands][1] == 'seek' and commands[#commands][2] == '20.000',
        'fMP4 backward-seek reload preserves unskipped sponsor segment across end-file')
    -- Segment 2 must remain marked skipped after reload
    sb_before = #commands
    observers['time-pos']('time-pos', 112.0)
    check(#commands == sb_before, 'fMP4 backward-seek reload preserves sponsor_skipped across end-file')

    -- Normal end-file clears segments
    events['end-file'](); events['file-loaded']()
    sb_before = #commands
    observers['time-pos']('time-pos', 12.0)
    check(#commands == sb_before, 'normal end-file clears SponsorBlock segments')

    -- lowtube-load clears segments
    payload = { { s = 10, e = 20, c = 'sponsor' } }
    messages['lowtube-sponsorblock']('{}')
    payload = { session = 'sb-2', debug = false, safe_seek = false, language = 'en', audio = '', url = 'stream-sb-2', options = { start = '0' } }
    messages['lowtube-load']('{}'); hooks['on_load'](); events['file-loaded']()
    sb_before = #commands
    observers['time-pos']('time-pos', 12.0)
    check(#commands == sb_before, 'lowtube-load clears SponsorBlock segments from previous video')

    -- The window stays open between two streams
    local function window_fixture(vid)
        fixture({ video = vid ~= 'no' })
        props['force-window'] = 'no'; props['auto-window-resize'] = 'yes'
        payload = { session = 'w', url = 'stream-w', audio = '', options = { vid = vid } }; props['path'] = 'stream-w'
        messages['lowtube-load']('{}'); hooks['on_load'](); events['file-loaded']()
    end
    window_fixture('auto')
    check(props['force-window'] == 'yes', 'an opened video keeps its window for the next stream')
    hooks['on_unload'](); events['end-file'](); props['idle-active'] = true
    check(props['force-window'] == 'yes' and props['auto-window-resize'] == 'no', 'the window and its size stay after the video')
    props['autofit-smaller'] = '480x270'; observers['idle-active']('idle-active', true)
    messages['lowtube-load']('{}'); messages['lowtube-close-window']()
    check(props['force-window'] == 'yes', 'closing an unused window is ignored once a load is under way')
    hooks['on_load'](); check(props['auto-window-resize'] == 'yes', 'the next video sizes the window again')
    events['file-loaded'](); events['playback-restart'](); check(props['autofit-smaller'] == '480x271', 'the window is fitted again after it was empty')
    events['playback-restart'](); check(props['autofit-smaller'] == '480x271', 'a seek does not fit the window again')
    messages['lowtube-stop']('keep-window'); check(props['force-window'] == 'yes' and commands[#commands][1] == 'stop', 'the host can stop a stream and keep the window')
    props['idle-active'] = true; messages['lowtube-close-window'](); check(props['force-window'] == 'no', 'the host closes a window that nothing will use')
    window_fixture('auto'); messages['lowtube-stop'](); check(props['force-window'] == 'no' and commands[#commands][1] == 'stop', 'a plain stop closes the window')
    window_fixture('auto'); bindings['CLOSE_WIN']()
    check(props['force-window'] == 'no' and commands[#commands][2] == 'lowtube-closed', 'closing the window is reported even when nothing is loaded')
    check(binding_names['q'] ~= 'lowtube-stop', 'the q binding does not replace the lowtube-stop message of the host')
    window_fixture('auto'); props['osd-dimensions'] = { w = 700, h = 394 }; hooks['on_preloaded']()
    check(table.concat(commands[#commands], ' ') == 'script-message lowtube-window-size 700 394', 'the host learns the window size before the next video changes it')
    local told = #commands; props['fullscreen'] = true; hooks['on_preloaded'](); props['fullscreen'] = false
    check(#commands == told, 'full screen is not reported as a window size')
    props['autofit-smaller'] = '338x256'; observers['idle-active']('idle-active', true); events['playback-restart']()
    check(props['autofit-smaller'] == '338x257', 'fitting again keeps the smallest size of a small window')
    window_fixture('no'); check(props['force-window'] == 'no', 'sound alone does not hold a window')
    window_fixture('auto'); payload = { session = 'x', url = 'stream-x', options = { vid = 'no' } }; messages['lowtube-load']('{}')
    check(props['force-window'] == 'no', 'switching to sound alone closes the window')

    window_fixture('auto'); events['end-file'](); messages['lowtube-offer-quality']('720', 'slow')
    check(bindings['ENTER'] == nil, 'no offer of a lower quality without a playing video')
    window_fixture('auto')
    messages['lowtube-offer-quality']('720', 'slow')
    check(last_osd == 'slow' and binding_names['ENTER'] == 'lowtube-offer-enter', 'the offer is shown and Enter accepts it')
    timeouts[#timeouts].fn(); check(bindings['ENTER'] == nil, 'Enter is free again when the text disappears')
    messages['lowtube-offer-quality']('720', 'slow'); bindings['ENTER']()
    local chosen = commands[#commands]
    check(chosen[2] == 'lowtube-quick' and chosen[3] == 'height' and chosen[4] == '720' and bindings['ENTER'] == nil, 'accepting changes the quality as the player menu does')
    messages['lowtube-offer-quality']('720', 'slow'); events['end-file']({ reason = 'eof' }); check(bindings['ENTER'] == nil, 'the offer ends with its video')

    -- benchmark/sample.lua checks (ported from benchmark/tests/test_sample.py)
    install_mocks({ paused = false, video = true, enabled = true })
    props['time-pos'] = 12; props['hwdec-current'] = 'dxva2'; props['path'] = 'secret URL'; props['cookies'] = 'secret'
    dofile('benchmark/sample.lua')
    local sample_tick = timers[1].fn
    sample_tick()
    check(not diagnostic_values['loaded'] and not diagnostic_values['ready'], 'benchmark sampler starts unloaded and unready')
    events['file-loaded'](); events['playback-restart'](); sample_tick()
    check(diagnostic_values['loaded'] and diagnostic_values['ready'] and diagnostic_values['restarts'] == 1, 'benchmark sampler tracks file-loaded and playback-restart')
    check(diagnostic_values['hwdec-current'] == 'dxva2' and diagnostic_values['time-pos'] == 12, 'benchmark sampler captures actual decoder and position')
    check(diagnostic_values['path'] == nil and diagnostic_values['cookies'] == nil, 'benchmark sampler excludes private path and cookies')
    check(commands[#commands][1] == 'script-message' and commands[#commands][2] == 'lowtube-benchmark-sample', 'benchmark sampler emits IPC message')
    events['end-file'](); sample_tick()
    check(diagnostic_values['ended'] == true, 'benchmark sampler records EOF state')

    print('PASS: 6 sampler checks (lifecycle, readiness, actual decoder, privacy, IPC, EOF)')
    print('TOTAL: ' .. n .. ' offline Lua checks passed')
end

local ok, err = xpcall(run_all, debug.traceback)
if not ok then
    io.stderr:write(tostring(err) .. '\n')
    os.exit(1)
end
os.exit(0)
