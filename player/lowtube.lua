-- Loaded explicitly by LowTube; automatic third-party script loading stays off.
local mp = require 'mp'
local options = require 'mp.options'
local opts = { safe_seek = true, language = 'en' }
options.read_options(opts, 'lowtube')
local labels = {
 en = {'Seeking — waiting for video…', 'Seek is taking too long. Playback remains paused; press Space to resume or try another position.', 'F4 / right-click: video settings'},
 uk = {'Перемотування — очікування відео…', 'Перемотування триває надто довго. Відтворення на паузі; натисни пробіл або обери іншу позицію.', 'F4 / права кнопка: параметри відео'},
 ru = {'Перемотка — ожидание видео…', 'Перемотка длится слишком долго. Воспроизведение на паузе; нажми пробел или выбери другую позицию.', 'F4 / правая кнопка: настройки видео'}
}
local text = labels[opts.language] or labels.en
local guard, timer
-- loaded_from: start of the last part of the file that was read without a gap; loaded_to: its end.
local loaded_from, loaded_to = 0, 0
local active_media, min_parsed_pos, seek_reload_active, seek_reload_pending, progress_active = nil, 0, false, nil, false
local sponsor_segments, sponsor_skipped, sponsor_pending_osd = {}, {}, nil
local sponsor_allowed = { sponsor = true, selfpromo = true, interaction = true, intro = true, outro = true }
local sponsor_labels = {
 en = { prefix = 'SponsorBlock: skipped ', sponsor = 'sponsor', selfpromo = 'self-promotion', interaction = 'interaction reminder', intro = 'intro', outro = 'outro' },
 uk = { prefix = 'SponsorBlock: пропущено ', sponsor = 'спонсора', selfpromo = 'саморекламу', interaction = 'заклик до взаємодії', intro = 'інтро', outro = 'аутро' },
 ru = { prefix = 'SponsorBlock: пропущено ', sponsor = 'спонсора', selfpromo = 'саморекламу', interaction = 'призыв к взаимодействию', intro = 'интро', outro = 'концовку' }
}
local copy_options, is_fmp4_vod, reload_at, reload_after, report_target, track_loaded
-- The seek guard pauses on its own. Everything that opens another stream needs the user's choice, so
-- the host reads the held state from user-data/lowtube-seek-hold next to the raw pause property.
-- A reload in place drops the guard before the old file ends; reload_paused keeps the choice until then.
local reload_paused
local function paused_intent()
 if reload_paused ~= nil then return reload_paused end
 if guard and guard.resume then return false end
 return mp.get_property_native('pause') == true
end
local function clear()
 if timer then timer:kill(); timer = nil end
 if guard then mp.set_property_native('user-data/lowtube-seek-hold', false) end
 guard = nil
end
local function clear_sponsorblock()
 sponsor_segments = {}
 sponsor_skipped = {}
 sponsor_pending_osd = nil
end
local function settings()
 mp.commandv('script-message', 'lowtube-settings')
end
mp.add_forced_key_binding('F4', 'lowtube-settings-key', settings)
mp.add_forced_key_binding('MBTN_RIGHT', 'lowtube-settings-mouse', settings)
mp.add_forced_key_binding('N', 'lowtube-next-video', function() mp.commandv('script-message', 'lowtube-next-request') end)
-- In the last chapter mpv's own 'add chapter 1' stops the file, which the host cannot tell from a
-- replacement load. Ask the host for the next video instead, like N, and keep playing until it opens.
local function next_chapter(osd)
 local current = mp.get_property_number('chapter')
 if current and current + 1 >= mp.get_property_number('chapters', 0) then
  mp.commandv('script-message', 'lowtube-next-request')
 else
  mp.commandv(osd, 'add', 'chapter', '1')
 end
end
mp.add_key_binding('PGUP', 'lowtube-next-chapter', function() next_chapter('osd-auto') end)
mp.add_key_binding('@', 'lowtube-next-chapter-alt', function() next_chapter('osd-auto') end)
mp.register_script_message('lowtube-next-chapter', function() next_chapter('osd-msg') end)
-- mpv handles both streams and audio-clock synchronization. Hold user pause
-- during a seek so already buffered audio cannot run ahead of a blocked frame.
mp.register_event('seek', function()
 if seek_reload_active then
  if progress_active then
   local target = mp.get_property_number('time-pos', -1)
   if target >= 0 and math.abs(target - min_parsed_pos) > 0.5 then seek_reload_pending = target; report_target(target) end
  end
  return
 end
 if is_fmp4_vod() then
  track_loaded()
  local target = mp.get_property_number('time-pos', -1)
  if target >= 0 and (target < loaded_from - 0.5 or (guard and guard.reload)) then reload_after(target); return end
  track_loaded(target)
 end
 if not opts.safe_seek or not mp.get_property_native('current-tracks/video') then return end
 local resume = not mp.get_property_native('pause')
 if guard and not resume then resume = guard.resume end
 clear()
 guard = {resume = resume, started = mp.get_time(), ready = false}
 mp.set_property_native('user-data/lowtube-seek-hold', resume)
 mp.set_property_native('pause', true)
 mp.osd_message(text[1], 2)
 timer = mp.add_periodic_timer(0.1, function()
  if not guard then return end
  if not mp.get_property_native('pause') then sponsor_pending_osd = nil; clear(); return end -- explicit user resume
  if guard.ready and not mp.get_property_native('seeking') then
   local resume_now = guard.resume
   local osd_after = sponsor_pending_osd
   sponsor_pending_osd = nil
   clear()
   if resume_now then mp.set_property_native('pause', false) end
   if osd_after then mp.osd_message(osd_after, 3) else mp.osd_message('', 0) end
  elseif mp.get_time() - guard.started >= 30 then
   sponsor_pending_osd = nil
   clear() -- fail paused, never release sound on a timeout
   mp.osd_message(text[2], 8)
  end
 end)
end)
mp.register_event('playback-restart', function() if guard then guard.ready = true end end)
mp.register_event('end-file', function() reload_paused = nil; clear() end)
mp.register_event('shutdown', clear)
mp.register_event('file-loaded', function() mp.osd_message(text[3], 3) end)


-- Playback diagnostics: bounded sampling, no media identifiers or network calls.
local diagnostic = false
local diagnostic_active = false
local diagnostic_properties = {'time-pos','duration','video-format','video-codec','video-params/w','video-params/h','video-params/pixelformat','container-fps','estimated-vf-fps','hwdec','hwdec-current','hwdec-interop','current-vo','gpu-context','audio-codec','audio-params/samplerate','frame-drop-count','decoder-frame-drop-count','mistimed-frame-count','vo-delayed-frame-count','avsync','total-avsync-change','demuxer-cache-duration','demuxer-cache-state/fw-bytes','demuxer-cache-state/underrun','cache-speed','paused-for-cache','cache-buffering-state','pause','seeking','speed','display-fps','estimated-display-fps','video-bitrate','audio-bitrate'}
local function diagnostic_sample()
 if not diagnostic or not diagnostic_active then return end
 local values = {}
 for _, key in ipairs(diagnostic_properties) do
  local value = mp.get_property_native(key)
  if type(value) == 'number' or type(value) == 'boolean' or type(value) == 'string' then values[key] = value end
 end
 mp.commandv('script-message', 'lowtube-debug', require('mp.utils').format_json(values))
end
mp.add_periodic_timer(2, diagnostic_sample)
mp.register_event('file-loaded', function() diagnostic_active = true; diagnostic_sample() end)
mp.register_event('end-file', function() diagnostic_sample(); diagnostic_active = false end)
mp.add_key_binding('F8', 'lowtube-debug-marker', function()
 if diagnostic then mp.commandv('script-message', 'lowtube-debug-mark'); diagnostic_sample(); mp.osd_message('Playback diagnostic sample recorded', 2) end
end)

-- One bounded IPC sample per five seconds (one second while the status screen is open).
-- Session IDs prevent late samples from the previous file changing the new resume point.
local progress_session, status_visible = '', false
local last_progress, progress_ticks = nil, 0
local function progress_sample(send,ending)
 if not progress_active or progress_session == '' then return end
 local p = {session=progress_session}
 for _,name in ipairs({'time-pos','duration','pause','paused-for-cache','seeking','cache-buffering-state','demuxer-cache-duration','video-codec','audio-codec','hwdec-current','video-params/w','video-params/h','container-fps','estimated-vf-fps','frame-drop-count','decoder-frame-drop-count','avsync','speed','volume','current-vo','gpu-context'}) do
  p[name] = mp.get_property_native(name)
 end
 if guard and guard.reload then p['time-pos'] = guard.reload end
 p['pause-intent'] = paused_intent()
 -- After the final sample the guard is gone; a late one would report its pause as the user's.
 if p['time-pos'] ~= nil and not (last_progress and last_progress.ending) then last_progress=p end
 if ending and last_progress then
  last_progress.ending=true
  if guard then last_progress.pause=not guard.resume end -- the seek guard's own pause is not the user's
 end
 if send and last_progress then mp.commandv('script-message','lowtube-progress',require('mp.utils').format_json(last_progress)) end
end
mp.add_periodic_timer(1,function()
 progress_ticks=progress_ticks+1
 progress_sample(status_visible or progress_ticks % 5 == 0)
 track_loaded()
end)
mp.register_script_message('lowtube-status-visible',function(value) status_visible=value=='yes';progress_sample(true) end)
-- Exactly one upcoming entry. Native mpv prefetch opens its main stream; external
-- audio is attached at on_load, before track selection. No second decoder/player.
local pending_load, pending_next, restore_cache, transition_controls
-- Per-file load options the user can change while playing. A reload or a prepared next video must
-- carry the current values, not the ones captured when its options were built.
local live_controls = {'af'}
-- The window outlives one stream: while the host opens another one or retries, closing and creating
-- it again would look like a restart of the player. Only a video that has opened sets the hold, and only
-- Stop, a video without a picture or the host's lowtube-close-window releases it.
local function hold_window(on)
 local value=on and 'yes' or 'no'
 if mp.get_property('force-window')~=value then mp.set_property('force-window',value) end
end
-- After an empty window mpv compares the new video with that window's default size, not with its real one,
-- and can leave it in the shape of an older video. Any changed limit makes mpv fit the window again: here the smallest size, by one pixel.
local refit=false
mp.observe_property('idle-active','bool',function(_,idle) if idle then refit=true end end)
mp.register_event('playback-restart',function()
 if not refit then return end
 refit=false
 if not mp.get_property_native('current-tracks/video') or mp.get_property_native('fullscreen') or mp.get_property_native('window-maximized') then return end
 local w,h=(mp.get_property('autofit-smaller') or ''):match('^(%d+)x(%d+)$')
 w,h=tonumber(w or 480),tonumber(h or 270)
 mp.set_property('autofit-smaller',string.format('%dx%d',w,h%2==0 and h+1 or h-1))
end)
local function attach_audio(data)
 local audio=data.audio
 mp.set_property_native('file-local-options/audio-files',audio and audio~='' and {audio} or {})
 local chapters=data.chapters_file
 mp.set_property_native('file-local-options/chapters-file',chapters and chapters~='' and chapters or '')
 local subtitle=data.subtitle
 if subtitle and subtitle~='' then
  mp.set_property_native('file-local-options/sub-files',{subtitle})
  mp.set_property_native('file-local-options/sub-auto','no')
  mp.set_property_native('file-local-options/sid','auto')
  mp.set_property_native('file-local-options/sub-visibility',true)
 else
  mp.set_property_native('file-local-options/sub-files',{})
  mp.set_property_native('file-local-options/sub-auto','no')
  mp.set_property_native('file-local-options/sid','no')
  mp.set_property_native('file-local-options/sub-visibility',false)
 end
end
local function cancel_next(ticket)
 if pending_next and (not ticket or pending_next.session==ticket) then
  pending_next=nil;transition_controls=nil
  mp.commandv('playlist-clear')
  mp.set_property_native('prefetch-playlist',false)
 end
end
copy_options = function(src)
 local out = {}
 if src then for k, v in pairs(src) do out[k] = v end end
 return out
end
is_fmp4_vod = function()
 if not active_media or not progress_active or progress_session == '' then return false end
 if mp.get_property_number('duration', 0) <= 0 then return false end
 local fmt = mp.get_property_native('file-format') or ''
 if fmt:find('mov', 1, true) or fmt:find('mp4', 1, true) then return true end
 -- WebM video often comes with M4A sound: its audio file has the same gaps.
 return (active_media.audio or '') ~= '' and mp.get_property_native('current-tracks/audio/codec') == 'aac'
end
-- FFmpeg plays only the fMP4 fragments it has already read, in file order. After a jump over unread
-- ones it cannot fill that gap: playback from any point before it, cached or not, ends up at
-- the later part. Remember where that part starts, so that such a seek reopens the stream.
-- A single file with picture and sound is not fragmented and needs none of this.
track_loaded = function(target)
 if not is_fmp4_vod() or (guard and guard.reload) then return end
 if (active_media.audio or '') == '' and active_media.options.vid ~= 'no' then return end
 local cache = mp.get_property_native('demuxer-cache-state')
 for _, range in ipairs(cache and cache['seekable-ranges'] or {}) do
  if range.start > loaded_to + 2 or (range.start < loaded_from and range['end'] >= loaded_from) then loaded_from = range.start end
  loaded_to = math.max(loaded_to, range['end'])
 end
 -- The next seek can come before the first packet here, but FFmpeg has read this part by then.
 if target and target > loaded_to + 2 then loaded_from = target; loaded_to = target end
end
-- A reload in place can fail to open. Tell the host where the user went first, so that recovery
-- continues there and not at the position before the seek.
report_target = function(target)
 progress_sample(false)
 if not last_progress then return end
 last_progress['time-pos'] = target
 mp.commandv('script-message', 'lowtube-progress', require('mp.utils').format_json(last_progress))
end
reload_at = function(target)
 target = math.max(0, target)
 report_target(target)
 local paused = paused_intent()
 local speed = mp.get_property_number('speed', 1)
 clear()
 cancel_next()
 local reload_opts = copy_options(active_media.options)
 reload_opts['start'] = string.format('%.3f', target)
 reload_opts['pause'] = paused and 'yes' or 'no'
 reload_opts['speed'] = tostring(speed)
 for _, name in ipairs(live_controls) do reload_opts[name] = mp.get_property(name) or reload_opts[name] end
 min_parsed_pos = target
 seek_reload_active = true; reload_paused = paused
 pending_load = {url = active_media.url, audio = active_media.audio, chapters_file = active_media.chapters_file, subtitle = active_media.subtitle}
 mp.commandv('script-message', 'lowtube-seek-reload', progress_session)
 local result, err = mp.command_native({name='loadfile', url=active_media.url, flags='replace', options=reload_opts})
 if result == nil and err then pending_load = nil; seek_reload_active = false; reload_paused = nil; mp.set_property_native('pause', paused) end
end
-- Repeated keys and a dragged seek bar send many seeks, and mpv refuses those that come while a stream
-- opens. Reopen it once they stop; until then the picture follows them and the sound is held.
reload_after = function(target)
 local resume = not paused_intent()
 clear()
 guard = {resume = resume, reload = target}
 mp.set_property_native('user-data/lowtube-seek-hold', resume)
 mp.set_property_native('pause', true)
 timer = mp.add_timeout(0.35, function() reload_at(target) end)
end
mp.register_script_message('lowtube-cancel-next',function(ticket) cancel_next(ticket);mp.commandv('script-message','lowtube-next-cancelled',ticket) end)
mp.register_script_message('lowtube-play-next',function(owner,ticket)
 if pending_next and pending_next.owner==owner and pending_next.session==ticket and progress_session==owner then
  mp.commandv('playlist-next','weak')
 else
  mp.commandv('script-message','lowtube-play-next-declined',ticket)
 end
end)
mp.register_script_message('lowtube-stage',function(payload)
 local data=require('mp.utils').parse_json(payload)
 if not data or data.owner~=progress_session or not progress_active or seek_reload_active then
  if data then mp.commandv('script-message','lowtube-stage-error',data.session) end
  return
 end
 cancel_next()
 pending_next=data
 local result,err=mp.command_native({name='loadfile',url=data.url,flags='append',options=data.options})
 if result==nil and err then pending_next=nil;mp.commandv('script-message','lowtube-stage-error',data.session);return end
 mp.set_property_native('prefetch-playlist',true)
 mp.commandv('script-message','lowtube-stage-ready',data.session)
end)
mp.add_hook('on_unload',50,function()
 -- An idle mpv would give the held window its default size. Keep the one of the last video until the next opens.
 mp.set_property('auto-window-resize','no')
 -- mpv delivers end-file to the host before a sample sent from that event. Send the final
 -- position while time-pos is still known, so a seek or skip to the end is not an early EOF.
 if not seek_reload_active then progress_sample(true,true) end
 if pending_next then
  transition_controls={pause=paused_intent(),speed=mp.get_property_native('speed')}
  for _,name in ipairs(live_controls) do transition_controls[name]=mp.get_property_native(name) end
 end
end)
-- The streams are open, the window still belongs to the previous video. The host compares its size with the one it knows.
mp.add_hook('on_preloaded',50,function()
 if mp.get_property_native('fullscreen') or mp.get_property_native('window-maximized') or mp.get_property_native('window-minimized') then return end
 local size=mp.get_property_native('osd-dimensions')
 if size and (size.w or 0)>0 and (size.h or 0)>0 then mp.commandv('script-message','lowtube-window-size',string.format('%d',size.w),string.format('%d',size.h)) end
end)
mp.add_hook('on_load',50,function()
 mp.set_property('auto-window-resize','yes')
 local path=mp.get_property_native('path')
 -- loadfile's option map accepts strings. Set the external audio list before track selection.
 if pending_load and path==pending_load.url then
  local data=pending_load;pending_load=nil
  attach_audio(data)
  return
 end
 if not pending_next or path~=pending_next.url then return end
 local data=pending_next;pending_next=nil;restore_cache=data
 local media_opts=copy_options(data.options)
 if data.cache_mib then media_opts['demuxer-max-bytes']=tostring(data.cache_mib)..'MiB' end
 if data.back_mib then media_opts['demuxer-max-back-bytes']=tostring(data.back_mib)..'MiB' end
 active_media={url=data.url,audio=data.audio,chapters_file=data.chapters_file,subtitle=data.subtitle,options=media_opts}
 min_parsed_pos=tonumber(media_opts['start']) or 0
 seek_reload_active=false;seek_reload_pending=nil
 if transition_controls then
  for name,value in pairs(transition_controls) do mp.set_property_native('file-local-options/'..name,value) end
  transition_controls=nil
 end
 progress_active=false;last_progress=nil;progress_session=data.session;progress_ticks=0
 clear_sponsorblock()
 attach_audio(data)
 mp.set_property_native('prefetch-playlist',false)
 mp.commandv('script-message','lowtube-next-start',data.session)
end)
mp.register_event('file-loaded',function()
 if restore_cache then
  mp.set_property_native('demuxer-max-bytes',restore_cache.cache_mib*1024*1024)
  mp.set_property_native('demuxer-max-back-bytes',restore_cache.back_mib*1024*1024)
  restore_cache=nil
 end
 -- The same entry was reopened (Ctrl+R in mpv): its final sample must not block the new ones.
 if last_progress and last_progress.ending then last_progress=nil end
 progress_active=true
 hold_window(mp.get_property_native('current-tracks/video')~=nil)
 loaded_from=min_parsed_pos;loaded_to=min_parsed_pos
 -- The finished video is still the previous playlist entry. mpv would reopen it without its audio and under this session.
 if not pending_next and mp.get_property_number('playlist-count',0)>1 then mp.commandv('playlist-clear') end
 progress_sample(true)
 if seek_reload_active then
  seek_reload_active=false
  if seek_reload_pending~=nil then
   local next_target=seek_reload_pending;seek_reload_pending=nil
   if next_target < min_parsed_pos - 0.5 then reload_at(next_target)
   else mp.commandv('seek', next_target, 'absolute') end
  end
 end
end)
mp.register_event('end-file',function() if not seek_reload_active then progress_sample(true);clear_sponsorblock() end;progress_active=false end)
-- Integer renderer rounding can leave a one-pixel edge at an otherwise fitted aspect.
-- Cover only those rounding pixels, preserving aspect and respecting user zoom.
local edge_zoom, edge_w, edge_h
local function clear_edge_fit()
 if edge_zoom and mp.get_property_number('video-zoom',0)==edge_zoom then
  mp.set_property_native('video-zoom',0)
 end
 edge_zoom=nil;edge_w=nil;edge_h=nil
end
local function fit_pixel_edges()
 if not progress_active or mp.get_property_native('fullscreen') or mp.get_property_native('window-maximized') then
  clear_edge_fit()
  return
 end
 local rect=mp.get_property_native('osd-dimensions')
 if not rect or not rect.w or not rect.h or rect.w<1 or rect.h<1 then return end
 if edge_zoom and edge_w==rect.w and edge_h==rect.h then return end
 if edge_zoom then clear_edge_fit();return end
 if mp.get_property_number('video-zoom',0)~=0 then return end
 local margin=math.max(rect.ml or 0,rect.mr or 0,rect.mt or 0,rect.mb or 0)
 if margin<=0 or margin>2 then return end
 edge_w,edge_h=rect.w,rect.h
 edge_zoom=math.log(1+2*margin/math.min(rect.w,rect.h))/math.log(2)
 mp.set_property_native('video-zoom',edge_zoom)
end
mp.observe_property('osd-dimensions','native',fit_pixel_edges)
mp.observe_property('fullscreen','bool',fit_pixel_edges)
mp.observe_property('window-maximized','bool',fit_pixel_edges)
mp.register_event('file-loaded',fit_pixel_edges)
mp.register_event('end-file',clear_edge_fit)
mp.register_event('shutdown',function() progress_sample(true);clear_sponsorblock() end)

-- Keep the idle process, not the previous stream or its demuxer buffer.
local function stop_idle(keep_window)
 local stopped_session=progress_session
 pending_load=nil;active_media=nil;min_parsed_pos=0;seek_reload_active=false;seek_reload_pending=nil
 progress_sample(true);progress_active=false;progress_session='';last_progress=nil;restore_cache=nil
 clear();clear_sponsorblock()
 -- Identify the closed session before playlist changes can produce late EOF/errors.
 mp.commandv('script-message','lowtube-stopped',stopped_session)
 if not keep_window then hold_window(false) end
 cancel_next();mp.commandv('stop')
end
-- Closing the window while nothing is loaded also has to cancel what the host is opening.
local function user_stop()
 stop_idle(false)
 mp.commandv('script-message','lowtube-closed')
end
mp.register_script_message('lowtube-stop',function(mode) stop_idle(mode=='keep-window') end)
mp.register_script_message('lowtube-close-window',function() if not pending_load and mp.get_property_native('idle-active') then hold_window(false) end end)
mp.add_forced_key_binding('CLOSE_WIN', 'lowtube-close', user_stop)
-- mpv also registers the binding name as a script message, so it must differ from the host's 'lowtube-stop'.
mp.add_forced_key_binding('q', 'lowtube-stop-key', user_stop)
mp.register_script_message('lowtube-load', function(payload)
 local data = require('mp.utils').parse_json(payload)
 if not data then return end
 cancel_next();restore_cache=nil
 progress_sample(true);progress_active=false;last_progress=nil;progress_session=data.session or '';progress_ticks=0
 clear();clear_sponsorblock()
 if data.options and data.options.vid=='no' then hold_window(false) end
 diagnostic = data.debug == true
 opts.safe_seek = data.safe_seek
 opts.language = data.language
 text = labels[opts.language] or labels.en
 pending_load=data
 active_media={url=data.url,audio=data.audio,chapters_file=data.chapters_file,subtitle=data.subtitle,options=copy_options(data.options)}
 min_parsed_pos=tonumber(data.options and data.options.start) or 0
 seek_reload_active=false;seek_reload_pending=nil
 local result, err = mp.command_native({name='loadfile', url=data.url, flags='replace', options=data.options})
 if result == nil and err then pending_load=nil;active_media=nil;min_parsed_pos=0;seek_reload_active=false;seek_reload_pending=nil;mp.commandv('script-message', 'lowtube-load-error', progress_session) end
end)
mp.register_script_message('lowtube-subtitle',function(payload)
 local data=require('mp.utils').parse_json(payload)
 if not data or not active_media or not progress_active or data.session~=progress_session then return end
 local sub=data.subtitle or ''
 active_media.subtitle=sub
 mp.set_property_native('file-local-options/sub-files',sub~='' and {sub} or {})
 mp.set_property_native('file-local-options/sub-auto','no')
 local tracks=mp.get_property_native('track-list') or {}
 for _,tr in ipairs(tracks) do
  if tr.type=='sub' and tr.external and tr.id then
   mp.commandv('sub-remove',tr.id)
  end
 end
 if sub~='' then
  local label=data.label or ''
  local lang=data.lang or ''
  if label~='' and lang~='' then
   mp.commandv('sub-add',sub,'select',label,lang)
  elseif label~='' then
   mp.commandv('sub-add',sub,'select',label)
  else
   mp.commandv('sub-add',sub,'select')
  end
  mp.set_property_native('file-local-options/sid','auto')
  mp.set_property_native('file-local-options/sub-visibility',true)
 else
  mp.set_property_native('file-local-options/sid','no')
  mp.set_property_native('file-local-options/sub-visibility',false)
 end
end)

mp.register_script_message('lowtube-sponsorblock',function(payload)
 local data=require('mp.utils').parse_json(payload)
 if type(data)~='table' then clear_sponsorblock();return end
 local parsed={}
 for _,item in ipairs(data) do
  if #parsed>=64 then break end
  if type(item)=='table' then
   local s=tonumber(item.s)
   local e=tonumber(item.e)
   local c=type(item.c)=='string' and item.c:lower() or ''
   if s and e and s==s and e==e and s~=math.huge and e~=math.huge and s>=0 and e>s and e<=864000 and sponsor_allowed[c] then
    parsed[#parsed+1]={s=s,e=e,c=c}
   end
  end
 end
 sponsor_segments=parsed
 sponsor_skipped={}
 sponsor_pending_osd=nil
end)
local function check_sponsorblock(_,pos)
 if #sponsor_segments==0 or not progress_active then return end
 if type(pos)~='number' or pos~=pos then return end
 if mp.get_property_native('pause')==true then return end
 if mp.get_property_native('seeking')==true then return end
 if guard~=nil or seek_reload_active then return end
 for i,seg in ipairs(sponsor_segments) do
  if not sponsor_skipped[i] and pos>=seg.s and pos<seg.e-0.25 then
   sponsor_skipped[i]=true
   local st=sponsor_labels[opts.language] or sponsor_labels.en
   local msg=st.prefix..(st[seg.c] or seg.c)
   sponsor_pending_osd=msg
   mp.commandv('seek',string.format('%.3f',seg.e),'absolute+exact')
   -- mpv delivers the seek event only after this handler returns. When that event will
   -- engage the guard, leave the notice to it instead of letting its message replace it.
   if guard==nil and not (opts.safe_seek and mp.get_property_native('current-tracks/video')) then
    sponsor_pending_osd=nil
    mp.osd_message(msg,3)
   end
   return
  end
 end
end
mp.observe_property('time-pos','number',check_sponsorblock)

-- Small settings menu. No timers or drawing while closed.
local menu_state = {height=720,h264=true,fps=true,language='en',busy=false,sub='off',sub_active='off',sub_tracks={},audio_lang='auto',audio_tracks={}}
local menu_open, menu_page, menu_index, menu_timer, menu_list_page = false, 'main', 1, nil, 1
local menu_overlay, menu_rows, menu_rect
local words = {
 en={'Resolution (maximum)','H.264 only','Up to 30 FPS','Playback speed','Always on top','Borderless window','Advanced settings','Back','On','Off','Applying…','Subtitles','Audio language','Auto','auto','Previous…','More…'},
 uk={'Роздільна здатність (максимум)','Лише H.264','До 30 кадрів/с','Швидкість відтворення','Поверх інших вікон','Вікно без рамки','Розширені налаштування','Назад','Увімк.','Вимк.','Застосування…','Субтитри','Мова аудіо','Авто','авто','Попередні…','Ще…'},
 ru={'Разрешение (максимум)','Только H.264','До 30 кадров/с','Скорость воспроизведения','Поверх других окон','Окно без рамки','Расширенные настройки','Назад','Вкл.','Выкл.','Применение…','Субтитры','Язык аудио','Авто','авто','Предыдущие…','Ещё…'}
}
local function esc_ass(s)
 return (tostring(s or ''):gsub('[\\{}\r\n]',' '))
end
local function sub_caption(track,t)
 local label=tostring((track and track.label) or (track and track.lang) or '')
 if track and track.auto then return label..' ('..t[15]..')' end
 return label
end
local function find_sub_label(tracks,lang,t)
 if not lang or lang=='' or lang=='off' then return t[10] end
 if tracks then
  for _,tr in ipairs(tracks) do
   if tr.lang==lang then return sub_caption(tr,t) end
  end
 end
 return tostring(lang)
end
local function find_audio_label(tracks,lang,t)
 if not lang or lang=='' or lang=='auto' then return t[14] end
 if tracks then
  for _,tr in ipairs(tracks) do
   if tr.lang==lang then return tostring(tr.label or tr.lang) end
  end
 end
 return tostring(lang)
end
local function paginate_rows(all_items,t)
 local page_size=12
 local total=#all_items
 local max_page=math.max(1,math.ceil(total/page_size))
 if menu_list_page<1 then menu_list_page=1 end
 if menu_list_page>max_page then menu_list_page=max_page end
 local start_idx=(menu_list_page-1)*page_size+1
 local end_idx=math.min(total,start_idx+page_size-1)
 local result={}
 for i=start_idx,end_idx do result[#result+1]=all_items[i] end
 if menu_list_page>1 then result[#result+1]={label='‹ '..t[16],list_page_delta=-1} end
 if end_idx<total then result[#result+1]={label=t[17]..' ›',list_page_delta=1} end
 result[#result+1]={label='‹ '..t[8],page='main'}
 return result
end
local function rows()
 local t=words[menu_state.language] or words.en
 if menu_page=='height' or menu_page=='speed' then
  local result={}
  local values=menu_page=='height' and {144,240,360,480,720,1080,1440,2160} or {0.25,0.5,0.75,1,1.25,1.5,1.75,2}
  local current=menu_page=='height' and menu_state.height or mp.get_property_number('speed',1)
  for _,v in ipairs(values) do result[#result+1]={label=tostring(v)..(menu_page=='height' and 'p' or 'x'),value=current==v and '✓' or '',key=menu_page,argument=tostring(v)} end
  result[#result+1]={label='‹ '..t[8],page='main'}
  return result
 end
 if menu_page=='subtitle' then
  local current=menu_state.sub_active or menu_state.sub or 'off'
  local all_items={{label=t[10],value=(current=='off' or current=='') and '✓' or '',key='subtitle',argument='off'}}
  local tracks=menu_state.sub_tracks or {}
  for _,tr in ipairs(tracks) do
   if tr.lang and tr.lang~='' then
    all_items[#all_items+1]={label=sub_caption(tr,t),value=current==tr.lang and '✓' or '',key='subtitle',argument=tr.lang}
   end
  end
  return paginate_rows(all_items,t)
 end
 if menu_page=='audio' then
  local current=menu_state.audio_lang or 'auto'
  local all_items={{label=t[14],value=(current=='auto' or current=='') and '✓' or '',key='audio_lang',argument='auto'}}
  local tracks=menu_state.audio_tracks or {}
  for _,tr in ipairs(tracks) do
   if tr.lang and tr.lang~='' then
    all_items[#all_items+1]={label=tostring(tr.label or tr.lang),value=current==tr.lang and '✓' or '',key='audio_lang',argument=tr.lang}
   end
  end
  return paginate_rows(all_items,t)
 end
 local function boolean(n,key,value) return {label=t[n],value=value and t[9] or t[10],key=key,argument=tostring(not value)} end
 local main={
  {label=t[1],value=tostring(menu_state.height)..'p  ›',page='height'},
  boolean(2,'h264',menu_state.h264),boolean(3,'fps',menu_state.fps),
  {label=t[4],value=tostring(mp.get_property_number('speed',1))..'x  ›',page='speed'},
  {label=t[12],value=find_sub_label(menu_state.sub_tracks,menu_state.sub_active or menu_state.sub or 'off',t)..'  ›',page='subtitle'}
 }
 if menu_state.audio_tracks and #menu_state.audio_tracks>1 then
  main[#main+1]={label=t[13],value=find_audio_label(menu_state.audio_tracks,menu_state.audio_lang or 'auto',t)..'  ›',page='audio'}
 end
 main[#main+1]=boolean(5,'ontop',mp.get_property_native('ontop')==true)
 main[#main+1]=boolean(6,'borderless',mp.get_property_native('border')==false)
 main[#main+1]={label=t[7],advanced=true}
 return main
end
local function draw_menu()
 if not menu_open then return end
 local w,h=mp.get_osd_size();if not w or not h or h<=0 then return end
 local width=w*720/h;local mw=math.min(460,width-20)
 menu_rows=rows();local x=width-mw-10;local y=720-95-#menu_rows*38
 menu_rect={x=x,y=y,w=mw,h=#menu_rows*38,scale=720/h}
 if not menu_overlay then menu_overlay=mp.create_osd_overlay('ass-events');menu_overlay.z=2000 end
 local a=require('mp.assdraw').ass_new()
 local function box(bx,by,bw,bh,color)
  a:new_event();a:append('{\\an7\\pos(0,0)\\bord0\\shad0\\1c&H'..color..'&\\1a&H18&}')
  a:draw_start();a:rect_cw(bx,by,bx+bw,by+bh);a:draw_stop()
 end
 local function label(px,py,text,align)
  a:new_event();a:append(string.format('{\\an%d\\pos(%f,%f)\\fnSegoe UI\\fs18\\bord0\\shad0\\1c&HFFFFFF&}',align,px,py));a:append(esc_ass(text))
 end
 box(x,y,mw,#menu_rows*38,'202020')
 for i,row in ipairs(menu_rows) do
  local ry=y+(i-1)*38
  if i==menu_index then box(x+2,ry+1,mw-4,36,'484848') end
  label(x+14,ry+9,row.label,7);label(x+mw-14,ry+9,row.value or '',9)
 end
 if menu_state.busy then
  box(x,y,mw,#menu_rows*38,'202020');label(x+14,y+15,(words[menu_state.language] or words.en)[11],7)
 end
 menu_overlay.res_x=width;menu_overlay.res_y=720;menu_overlay.data=a.text;menu_overlay:update()
end
local function close_menu()
 if not menu_open then return end
 menu_open=false
 if menu_timer then menu_timer:kill();menu_timer=nil end
 if menu_overlay then menu_overlay:remove() end
 for _,k in ipairs({'click','esc','up','down','enter','right','f4','move','double'}) do mp.remove_key_binding('lowtube-menu-'..k) end
 mp.commandv('script-message-to','lowtube_osc','osc-visibility','auto','no-osd')
end
local function activate_menu(index)
 if menu_state.busy then return end
 local row=menu_rows and menu_rows[index];if not row then return end
 if row.page then menu_page=row.page;menu_list_page=1;menu_index=1;draw_menu()
 elseif row.list_page_delta then menu_list_page=menu_list_page+row.list_page_delta;menu_index=1;draw_menu()
 elseif row.advanced then close_menu();settings()
 elseif row.key then
  menu_state.busy=true;draw_menu()
  mp.commandv('script-message','lowtube-quick',row.key,row.argument)
 end
end
local function mouse_row()
 if not menu_rect then return nil end
 local x,y=mp.get_mouse_pos();x=x*menu_rect.scale;y=y*menu_rect.scale
 if x<menu_rect.x or x>menu_rect.x+menu_rect.w or y<menu_rect.y or y>=menu_rect.y+menu_rect.h then return nil end
 return math.floor((y-menu_rect.y)/38)+1
end
mp.register_script_message('lowtube-menu-toggle',function()
 if menu_open then close_menu();return end
 menu_open=true;menu_page='main';menu_list_page=1;menu_index=1
 mp.commandv('script-message-to','lowtube_osc','osc-visibility','never','no-osd')
 mp.add_forced_key_binding('MBTN_LEFT','lowtube-menu-click',function() local i=mouse_row();if i then activate_menu(i) else close_menu() end end)
 mp.add_forced_key_binding('MBTN_LEFT_DBL','lowtube-menu-double',function() end)
 mp.add_forced_key_binding('ESC','lowtube-menu-esc',close_menu)
 mp.add_forced_key_binding('UP','lowtube-menu-up',function() menu_index=math.max(1,menu_index-1);draw_menu() end,{repeatable=true})
 mp.add_forced_key_binding('DOWN','lowtube-menu-down',function() menu_index=math.min(#rows(),menu_index+1);draw_menu() end,{repeatable=true})
 mp.add_forced_key_binding('ENTER','lowtube-menu-enter',function() activate_menu(menu_index) end)
 mp.add_forced_key_binding('MBTN_RIGHT','lowtube-menu-right',function() close_menu();settings() end)
 mp.add_forced_key_binding('F4','lowtube-menu-f4',function() close_menu();settings() end)
 mp.add_forced_key_binding('MOUSE_MOVE','lowtube-menu-move',function() local i=mouse_row();if i and i~=menu_index then menu_index=i;draw_menu() end end)
 draw_menu();menu_timer=mp.add_periodic_timer(0.25,draw_menu)
end)
-- The host saw that most frames are skipped. Enter accepts the lower quality while the text is visible.
local offer_timer
local function end_offer()
 if offer_timer then offer_timer:kill();offer_timer=nil end
 mp.remove_key_binding('lowtube-offer-enter')
end
mp.register_script_message('lowtube-offer-quality',function(height,text)
 end_offer()
 if not progress_active then return end
 mp.osd_message(text,12)
 mp.add_forced_key_binding('ENTER','lowtube-offer-enter',function() end_offer();mp.osd_message('',0);mp.commandv('script-message','lowtube-quick','height',height) end)
 offer_timer=mp.add_timeout(12,end_offer)
end)
mp.register_event('end-file',end_offer)
mp.register_script_message('lowtube-menu-state',function(payload)
 local value=require('mp.utils').parse_json(payload)
 if value then
  if value.sub==nil then value.sub='off' end
  if value.sub_active==nil then value.sub_active='off' end
  if value.sub_tracks==nil then value.sub_tracks={} end
  if value.audio_lang==nil then value.audio_lang='auto' end
  if value.audio_tracks==nil then value.audio_tracks={} end
  menu_state=value;draw_menu()
 end
end)
mp.register_event('end-file',close_menu)
mp.register_event('shutdown',close_menu)
