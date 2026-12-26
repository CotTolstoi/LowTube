using System;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Windows.Forms;

namespace LowTube {
    public enum PlayerShortcut { None, PlayPause, Mute, Next, SeekBack10, SeekForward10 }
    public sealed class MiniPlayerBar : Panel {
        enum IconKind { Play, Pause, Next, Stop, Volume, Muted }

        sealed class IconButton : Button {
            IconKind icon;
            public IconKind Icon {
                get { return icon; }
                set { if (icon != value) { icon = value; Invalidate(); } }
            }
            public IconButton(IconKind kind, string name) {
                icon = kind;
                Name = name;
                Text = "";
                FlatStyle = FlatStyle.Flat;
                Padding = Padding.Empty;
                Margin = Padding.Empty;
                TabStop = false;
            }
            protected override void OnPaint(PaintEventArgs e) {
                base.OnPaint(e);
                var g = e.Graphics;
                var prev = g.SmoothingMode;
                g.SmoothingMode = SmoothingMode.AntiAlias;
                try {
                    Color fg = Enabled ? Theme.Text : Theme.DisabledButtonText;
                    int s = Math.Max(10, Math.Min(ClientSize.Width, ClientSize.Height) - 10);
                    float cx = ClientSize.Width / 2f;
                    float cy = ClientSize.Height / 2f;
                    float left = cx - s * 0.42f;
                    float right = cx + s * 0.42f;
                    float top = cy - s * 0.42f;
                    float bottom = cy + s * 0.42f;
                    using (var brush = new SolidBrush(fg))
                    using (var pen = new Pen(fg, Math.Max(1.6f, s / 8.5f)) { StartCap = LineCap.Round, EndCap = LineCap.Round }) {
                        if (icon == IconKind.Play) {
                            g.FillPolygon(brush, new[] {
                                new PointF(cx - s * 0.28f, top),
                                new PointF(cx - s * 0.28f, bottom),
                                new PointF(cx + s * 0.42f, cy)
                            });
                        } else if (icon == IconKind.Pause) {
                            float barW = Math.Max(2.2f, s * 0.22f);
                            float barH = s * 0.78f;
                            float y = cy - barH / 2f;
                            g.FillRectangle(brush, cx - barW * 1.45f, y, barW, barH);
                            g.FillRectangle(brush, cx + barW * 0.45f, y, barW, barH);
                        } else if (icon == IconKind.Next) {
                            float triW = s * 0.56f;
                            float triTop = cy - s * 0.36f;
                            float triBot = cy + s * 0.36f;
                            float triLeft = cx - s * 0.40f;
                            g.FillPolygon(brush, new[] {
                                new PointF(triLeft, triTop),
                                new PointF(triLeft, triBot),
                                new PointF(triLeft + triW, cy)
                            });
                            float barW = Math.Max(2f, s * 0.16f);
                            g.FillRectangle(brush, triLeft + triW + 1f, triTop, barW, triBot - triTop);
                        } else if (icon == IconKind.Stop) {
                            float box = s * 0.68f;
                            g.FillRectangle(brush, cx - box / 2f, cy - box / 2f, box, box);
                        } else {
                            float spLeft = left;
                            float spMid = left + s * 0.22f;
                            float spFront = left + s * 0.46f;
                            float spTop = cy - s * 0.18f;
                            float spBot = cy + s * 0.18f;
                            g.FillPolygon(brush, new[] {
                                new PointF(spLeft, spTop),
                                new PointF(spMid, spTop),
                                new PointF(spFront, top + s * 0.04f),
                                new PointF(spFront, bottom - s * 0.04f),
                                new PointF(spMid, spBot),
                                new PointF(spLeft, spBot)
                            });
                            if (icon == IconKind.Volume) {
                                g.DrawArc(pen, spFront - s * 0.06f, cy - s * 0.22f, s * 0.26f, s * 0.44f, -55f, 110f);
                                g.DrawArc(pen, spFront - s * 0.04f, cy - s * 0.38f, s * 0.46f, s * 0.76f, -55f, 110f);
                            } else {
                                float x1 = spFront + s * 0.12f;
                                float x2 = right;
                                float y1 = cy - s * 0.18f;
                                float y2 = cy + s * 0.18f;
                                g.DrawLine(pen, x1, y1, x2, y2);
                                g.DrawLine(pen, x2, y1, x1, y2);
                            }
                        }
                    }
                } finally {
                    g.SmoothingMode = prev;
                }
            }
        }

        sealed class MiniSeekBar : Control {
            double ratio;
            double duration;
            bool live;
            bool hovered;
            bool dragging;
            double dragRatio;

            public event Action<double> PreviewRatioChanged;
            public event Action<double> SeekCommitted;
            public event Action DragCancelled;

            public MiniSeekBar() {
                Name = "MiniPlayerSeek";
                DoubleBuffered = true;
                SetStyle(ControlStyles.UserPaint | ControlStyles.AllPaintingInWmPaint | ControlStyles.OptimizedDoubleBuffer | ControlStyles.ResizeRedraw, true);
                Cursor = Cursors.Hand;
            }

            public bool IsDragging { get { return dragging; } }

            public void SetState(double positionSeconds, double durationSeconds, bool isLive) {
                bool changed = Math.Abs(duration - durationSeconds) > 0.001 || live != isLive;
                duration = durationSeconds > 0 && !Double.IsNaN(durationSeconds) && !Double.IsInfinity(durationSeconds) ? durationSeconds : 0;
                live = isLive;
                Cursor = (!live && duration > 0) ? Cursors.Hand : Cursors.Default;
                if (!dragging) {
                    double nextRatio = duration > 0 ? ClampSeekRatio(positionSeconds / duration) : (live ? 1.0 : 0.0);
                    if (Math.Abs(nextRatio - ratio) > 0.0005 || changed) {
                        ratio = nextRatio;
                        Invalidate();
                    }
                } else if (changed) {
                    Invalidate();
                }
            }

            double RatioFromPoint(int x) {
                int pad = Math.Max(5, Height / 3);
                int trackW = Math.Max(1, Width - pad * 2);
                return ClampSeekRatio((double)(x - pad) / trackW);
            }

            protected override void OnMouseEnter(EventArgs e) {
                base.OnMouseEnter(e);
                hovered = true;
                Invalidate();
            }

            protected override void OnMouseLeave(EventArgs e) {
                base.OnMouseLeave(e);
                hovered = false;
                if (!dragging) Invalidate();
            }

            protected override void OnMouseDown(MouseEventArgs e) {
                base.OnMouseDown(e);
                if (e.Button != MouseButtons.Left || live || duration <= 0) return;
                dragging = true;
                Capture = true;
                dragRatio = RatioFromPoint(e.X);
                Invalidate();
                if (PreviewRatioChanged != null) PreviewRatioChanged(dragRatio);
            }

            protected override void OnMouseMove(MouseEventArgs e) {
                base.OnMouseMove(e);
                if (!dragging) return;
                double next = RatioFromPoint(e.X);
                if (Math.Abs(next - dragRatio) > 0.0005) {
                    dragRatio = next;
                    Invalidate();
                    if (PreviewRatioChanged != null) PreviewRatioChanged(dragRatio);
                }
            }

            protected override void OnMouseUp(MouseEventArgs e) {
                base.OnMouseUp(e);
                if (!dragging || e.Button != MouseButtons.Left) return;
                dragging = false;
                Capture = false;
                double committed = RatioFromPoint(e.X);
                ratio = committed;
                Invalidate();
                if (!live && duration > 0 && SeekCommitted != null) SeekCommitted(committed);
            }

            // A dialog, a window switch or another mouse button took the capture: MouseUp never comes.
            protected override void OnMouseCaptureChanged(EventArgs e) {
                base.OnMouseCaptureChanged(e);
                if (!dragging || Capture) return;
                dragging = false;
                Invalidate();
                if (DragCancelled != null) DragCancelled();
            }

            protected override void OnPaint(PaintEventArgs e) {
                base.OnPaint(e);
                var g = e.Graphics;
                using (var bg = new SolidBrush(Theme.Window)) g.FillRectangle(bg, ClientRectangle);
                int pad = Math.Max(5, Height / 3);
                int trackW = Width - pad * 2;
                if (trackW <= 2) return;
                bool scrubbable = !live && duration > 0;
                bool active = scrubbable && (hovered || dragging);
                int barH = active ? Math.Max(4, Height / 4) : Math.Max(3, Height / 6);
                int barY = (Height - barH) / 2;
                double shown = dragging ? dragRatio : ratio;
                int fillW = scrubbable ? (int)Math.Round(trackW * shown) : (live ? trackW : 0);

                using (var trackBrush = new SolidBrush(Theme.Divider))
                    g.FillRectangle(trackBrush, pad, barY, trackW, barH);
                if (fillW > 0) {
                    using (var fillBrush = new SolidBrush(Theme.NavAccent))
                        g.FillRectangle(fillBrush, pad, barY, Math.Min(trackW, fillW), barH);
                }
                if (active) {
                    var prev = g.SmoothingMode;
                    g.SmoothingMode = SmoothingMode.AntiAlias;
                    try {
                        int d = Math.Max(10, barH * 2 + 2);
                        float kx = pad + Math.Min(trackW, fillW) - d / 2f;
                        float ky = (Height - d) / 2f;
                        using (var knobBrush = new SolidBrush(Theme.NavAccent))
                            g.FillEllipse(knobBrush, kx, ky, d, d);
                    } finally {
                        g.SmoothingMode = prev;
                    }
                }
            }
        }

        sealed class MiniVolumeSlider : Control {
            int volume = 100;
            bool hovered;
            bool dragging;

            public event Action<int> VolumeChanged;

            public MiniVolumeSlider() {
                Name = "MiniPlayerVolume";
                DoubleBuffered = true;
                SetStyle(ControlStyles.UserPaint | ControlStyles.AllPaintingInWmPaint | ControlStyles.OptimizedDoubleBuffer | ControlStyles.ResizeRedraw, true);
                Cursor = Cursors.Hand;
            }

            public void SetVolume(int next) {
                int clamped = ClampVolume(next);
                if (dragging || clamped == volume) return;
                volume = clamped;
                Invalidate();
            }

            int VolumeFromPoint(int x) {
                int pad = Math.Max(5, Height / 3);
                int trackW = Math.Max(1, Width - pad * 2);
                double r = ClampSeekRatio((double)(x - pad) / trackW);
                return ClampVolume((int)Math.Round(r * 100.0));
            }

            protected override void OnMouseEnter(EventArgs e) {
                base.OnMouseEnter(e);
                hovered = true;
                Invalidate();
            }

            protected override void OnMouseLeave(EventArgs e) {
                base.OnMouseLeave(e);
                hovered = false;
                if (!dragging) Invalidate();
            }

            protected override void OnMouseDown(MouseEventArgs e) {
                base.OnMouseDown(e);
                if (e.Button != MouseButtons.Left) return;
                dragging = true;
                Capture = true;
                int next = VolumeFromPoint(e.X);
                if (next != volume) {
                    volume = next;
                    Invalidate();
                    if (VolumeChanged != null) VolumeChanged(volume);
                }
            }

            protected override void OnMouseMove(MouseEventArgs e) {
                base.OnMouseMove(e);
                if (!dragging) return;
                int next = VolumeFromPoint(e.X);
                if (next != volume) {
                    volume = next;
                    Invalidate();
                    if (VolumeChanged != null) VolumeChanged(volume);
                }
            }

            protected override void OnMouseUp(MouseEventArgs e) {
                base.OnMouseUp(e);
                if (!dragging || e.Button != MouseButtons.Left) return;
                dragging = false;
                Capture = false;
                int next = VolumeFromPoint(e.X);
                if (next != volume) {
                    volume = next;
                    if (VolumeChanged != null) VolumeChanged(volume);
                }
                Invalidate();
            }

            protected override void OnMouseCaptureChanged(EventArgs e) {
                base.OnMouseCaptureChanged(e);
                if (!dragging || Capture) return;
                dragging = false;
                Invalidate();
            }

            protected override void OnPaint(PaintEventArgs e) {
                base.OnPaint(e);
                var g = e.Graphics;
                using (var bg = new SolidBrush(Theme.Window)) g.FillRectangle(bg, ClientRectangle);
                int pad = Math.Max(5, Height / 3);
                int trackW = Width - pad * 2;
                if (trackW <= 2) return;
                bool active = hovered || dragging;
                int barH = active ? 4 : 3;
                int barY = (Height - barH) / 2;
                int fillW = (int)Math.Round(trackW * (volume / 100.0));

                using (var trackBrush = new SolidBrush(Theme.Divider))
                    g.FillRectangle(trackBrush, pad, barY, trackW, barH);
                if (fillW > 0) {
                    using (var fillBrush = new SolidBrush(active ? Theme.NavAccent : Theme.Text))
                        g.FillRectangle(fillBrush, pad, barY, Math.Min(trackW, fillW), barH);
                }
                if (active) {
                    var prev = g.SmoothingMode;
                    g.SmoothingMode = SmoothingMode.AntiAlias;
                    try {
                        int d = 9;
                        float kx = pad + Math.Min(trackW, fillW) - d / 2f;
                        float ky = (Height - d) / 2f;
                        using (var knobBrush = new SolidBrush(Theme.NavAccent))
                            g.FillEllipse(knobBrush, kx, ky, d, d);
                    } finally {
                        g.SmoothingMode = prev;
                    }
                }
            }
        }

        readonly ToolTip tips = new ToolTip();
        readonly IconButton playPauseButton;
        readonly Button back10Button;
        readonly Button forward10Button;
        readonly IconButton nextButton;
        readonly IconButton stopButton;
        readonly Label currentTimeLabel;
        readonly MiniSeekBar seekBar;
        readonly Label totalTimeLabel;
        readonly IconButton muteButton;
        readonly MiniVolumeSlider volumeSlider;
        readonly PictureBox thumbBox;
        readonly Label titleLabel;
        readonly Label channelLabel;
        readonly Button videoSwitchButton;
        readonly Button focusPlayerButton;
        readonly CheckBox onTopCheck;

        bool audioMode;
        bool isLive;
        bool paused;
        bool muted;
        double currentPos;
        double currentDuration;
        bool updatingOnTop;
        bool disposed;

        public event Action PlayPauseRequested;
        public event Action<int> SeekDeltaRequested;
        public event Action<double> SeekAbsoluteRequested;
        public event Action NextRequested;
        public event Action StopRequested;
        public event Action<int> VolumeChanged;
        public event Action MuteToggled;
        public event Action SwitchToVideoRequested;
        public event Action FocusPlayerRequested;
        public event Action<bool> OnTopChanged;
        public event Action<Control, Point> ContextRequested;

        public MiniPlayerBar() {
            Name = "MiniPlayerBar";
            Dock = DockStyle.Fill;
            Margin = Padding.Empty;
            DoubleBuffered = true;
            SetStyle(ControlStyles.ResizeRedraw, true);

            playPauseButton = new IconButton(IconKind.Pause, "MiniPlayerPlayPause");
            back10Button = new Button { Name = "MiniPlayerBack10", Text = L.T("−10 s"), FlatStyle = FlatStyle.Flat, Padding = Padding.Empty, Margin = Padding.Empty, TabStop = false };
            forward10Button = new Button { Name = "MiniPlayerForward10", Text = L.T("+10 s"), FlatStyle = FlatStyle.Flat, Padding = Padding.Empty, Margin = Padding.Empty, TabStop = false };
            nextButton = new IconButton(IconKind.Next, "MiniPlayerNext");
            stopButton = new IconButton(IconKind.Stop, "MiniPlayerStop");

            currentTimeLabel = new Label { Name = "MiniPlayerCurrentTime", Text = "0:00", Tag = "data", TextAlign = ContentAlignment.MiddleRight, AutoSize = false, Margin = Padding.Empty };
            seekBar = new MiniSeekBar();
            totalTimeLabel = new Label { Name = "MiniPlayerTotalTime", Text = "--:--", Tag = "data", TextAlign = ContentAlignment.MiddleLeft, AutoSize = false, Margin = Padding.Empty };

            muteButton = new IconButton(IconKind.Volume, "MiniPlayerMute");
            volumeSlider = new MiniVolumeSlider();

            thumbBox = new PictureBox { Name = "MiniPlayerThumb", SizeMode = PictureBoxSizeMode.Zoom, Margin = Padding.Empty, Visible = false };
            titleLabel = new Label { Name = "MiniPlayerTitle", Tag = "data", UseMnemonic = false, AutoEllipsis = true, TextAlign = ContentAlignment.BottomLeft, AutoSize = false, Margin = Padding.Empty };
            channelLabel = new Label { Name = "MiniPlayerChannel", Tag = "data", UseMnemonic = false, AutoEllipsis = true, TextAlign = ContentAlignment.TopLeft, AutoSize = false, Margin = Padding.Empty };

            videoSwitchButton = new Button { Name = "MiniPlayerVideo", Text = L.T("Video"), FlatStyle = FlatStyle.Flat, Padding = Padding.Empty, Margin = Padding.Empty, Visible = false };
            focusPlayerButton = new Button { Name = "MiniPlayerFocus", Text = L.T("Player"), FlatStyle = FlatStyle.Flat, Padding = Padding.Empty, Margin = Padding.Empty, Visible = true };
            onTopCheck = new CheckBox { Name = "MiniPlayerOnTop", Text = L.T(L.CompactKey("Always on top")), AutoSize = false, Padding = Padding.Empty, Margin = Padding.Empty, Visible = true };

            Controls.AddRange(new Control[] {
                playPauseButton, back10Button, forward10Button, nextButton, stopButton,
                currentTimeLabel, seekBar, totalTimeLabel,
                muteButton, volumeSlider,
                thumbBox, titleLabel, channelLabel,
                videoSwitchButton, focusPlayerButton, onTopCheck
            });

            playPauseButton.Click += delegate { if (PlayPauseRequested != null) PlayPauseRequested(); };
            back10Button.Click += delegate { if (SeekDeltaRequested != null) SeekDeltaRequested(-10); };
            forward10Button.Click += delegate { if (SeekDeltaRequested != null) SeekDeltaRequested(10); };
            nextButton.Click += delegate { if (NextRequested != null) NextRequested(); };
            stopButton.Click += delegate { if (StopRequested != null) StopRequested(); };
            muteButton.Click += delegate { if (MuteToggled != null) MuteToggled(); };
            videoSwitchButton.Click += delegate { if (SwitchToVideoRequested != null) SwitchToVideoRequested(); };
            focusPlayerButton.Click += delegate { if (FocusPlayerRequested != null) FocusPlayerRequested(); };
            onTopCheck.CheckedChanged += delegate {
                if (!updatingOnTop && OnTopChanged != null) OnTopChanged(onTopCheck.Checked);
            };
            seekBar.PreviewRatioChanged += delegate(double r) {
                if (currentDuration > 0 && !isLive) currentTimeLabel.Text = Ui.Time(SeekPositionFromRatio(r, currentDuration));
            };
            seekBar.SeekCommitted += delegate(double r) {
                double target = SeekPositionFromRatio(r, currentDuration);
                if (!isLive && currentDuration > 0 && SeekAbsoluteRequested != null) SeekAbsoluteRequested(target);
            };
            seekBar.DragCancelled += delegate { currentTimeLabel.Text = Ui.Time(currentPos); };
            volumeSlider.VolumeChanged += delegate(int vol) {
                if (VolumeChanged != null) VolumeChanged(vol);
            };
            MouseEventHandler contextClick = delegate(object sender, MouseEventArgs e) {
                var src = sender as Control;
                if (e.Button == MouseButtons.Right && ContextRequested != null && src != null) ContextRequested(src, e.Location);
            };
            MouseUp += contextClick;
            thumbBox.MouseUp += contextClick;
            titleLabel.MouseUp += contextClick;
            channelLabel.MouseUp += contextClick;
            currentTimeLabel.MouseUp += contextClick;
            totalTimeLabel.MouseUp += contextClick;

            UpdateTitleFont();
            ApplyLocalizedTooltips();
            ApplyTheme();
            ArrangeControls();
        }

        public static double ClampSeekRatio(double ratio) {
            if (Double.IsNaN(ratio) || Double.IsInfinity(ratio) || ratio < 0) return 0;
            return ratio > 1 ? 1 : ratio;
        }

        public static double SeekPositionFromRatio(double ratio, double duration) {
            if (Double.IsNaN(duration) || Double.IsInfinity(duration) || duration <= 0) return 0;
            return ClampSeekRatio(ratio) * duration;
        }

        public static int ClampVolume(int volume) {
            if (volume < 0) return 0;
            return volume > 100 ? 100 : volume;
        }

        public static PlayerShortcut ShortcutFor(Keys keyData, bool barActive, Control focused, bool modalOpen) {
            if (!barActive || modalOpen) return PlayerShortcut.None;

            bool inTextOrInput = false;
            bool inInteractiveControl = false;
            bool inVideoGrid = false;
            for (Control c = focused; c != null; c = c.Parent) {
                if (c is TextBoxBase || c is ComboBox || c is NumericUpDown) inTextOrInput = true;
                else if (c is TrackBar || c is ListBox || c is CheckBox || c is ButtonBase) inInteractiveControl = true;
                else if (c is VideoGrid) inVideoGrid = true;
            }

            Keys modifiers = keyData & Keys.Modifiers;
            Keys key = keyData & Keys.KeyCode;

            if (modifiers == Keys.Alt) {
                if (inTextOrInput) return PlayerShortcut.None;
                if (key == Keys.Left) return PlayerShortcut.SeekBack10;
                if (key == Keys.Right) return PlayerShortcut.SeekForward10;
                return PlayerShortcut.None;
            }

            if (modifiers != Keys.None) return PlayerShortcut.None;
            if (inTextOrInput || inInteractiveControl) return PlayerShortcut.None;

            switch (key) {
                case Keys.Space: return PlayerShortcut.PlayPause;
                case Keys.M: return PlayerShortcut.Mute;
                case Keys.N: return PlayerShortcut.Next;
                case Keys.J: return PlayerShortcut.SeekBack10;
                case Keys.L: return PlayerShortcut.SeekForward10;
                case Keys.Left: return inVideoGrid ? PlayerShortcut.None : PlayerShortcut.SeekBack10;
                case Keys.Right: return inVideoGrid ? PlayerShortcut.None : PlayerShortcut.SeekForward10;
                default: return PlayerShortcut.None;
            }
        }

        public bool ExecuteShortcut(PlayerShortcut shortcut) {
            switch (shortcut) {
                case PlayerShortcut.PlayPause:
                    if (PlayPauseRequested != null) PlayPauseRequested();
                    return true;
                case PlayerShortcut.Mute:
                    if (MuteToggled != null) MuteToggled();
                    return true;
                case PlayerShortcut.Next:
                    if (NextRequested != null) NextRequested();
                    return true;
                case PlayerShortcut.SeekBack10:
                    if (SeekDeltaRequested != null) SeekDeltaRequested(-10);
                    return true;
                case PlayerShortcut.SeekForward10:
                    if (SeekDeltaRequested != null) SeekDeltaRequested(10);
                    return true;
                default:
                    return false;
            }
        }

        public int PreferredHeight(Font font) {
            Font f = font ?? Font;
            int lineH = TextRenderer.MeasureText("Agpq", f).Height;
            int padY = Math.Max(5, lineH / 3);
            int btnH = Math.Max(26, lineH + 8);
            int textBlockH = lineH * 2 + 2;
            return Math.Max(54, Math.Max(btnH, textBlockH) + padY * 2 + 2);
        }

        public void SetTrack(string id, string title, string channel, bool isAudioMode, bool live, Image thumbnail) {
            audioMode = isAudioMode;
            isLive = live;
            currentPos = 0;
            currentDuration = 0;
            paused = false;
            playPauseButton.Icon = IconKind.Pause;

            titleLabel.Text = String.IsNullOrWhiteSpace(title) ? "LowTube" : title.Trim();
            channelLabel.Text = channel ?? "";

            var old = thumbBox.Image;
            thumbBox.Image = thumbnail;
            if (old != null && !Object.ReferenceEquals(old, thumbnail)) old.Dispose();

            currentTimeLabel.Text = "0:00";
            totalTimeLabel.Text = live ? L.T("LIVE") : "--:--";
            seekBar.SetState(0, 0, live);

            videoSwitchButton.Visible = audioMode;
            focusPlayerButton.Visible = !audioMode;
            onTopCheck.Visible = !audioMode;

            ApplyLocalizedTooltips();
            ArrangeControls();
        }

        public void SetOnTop(bool onTop) {
            updatingOnTop = true;
            try { onTopCheck.Checked = onTop; }
            finally { updatingOnTop = false; }
        }

        public void SetPaused(bool isPaused) {
            if (paused == isPaused) return;
            paused = isPaused;
            playPauseButton.Icon = paused ? IconKind.Play : IconKind.Pause;
            string tip = L.T(paused ? "Resume" : "Pause");
            tips.SetToolTip(playPauseButton, tip);
            playPauseButton.AccessibleName = tip;
        }

        public void UpdateAudio(double? volume, bool? isMuted) {
            if (isMuted.HasValue && muted != isMuted.Value) {
                muted = isMuted.Value;
                muteButton.Icon = muted ? IconKind.Muted : IconKind.Volume;
                string tip = L.T(muted ? "Unmute" : "Mute");
                tips.SetToolTip(muteButton, tip);
                muteButton.AccessibleName = tip;
            }
            if (volume.HasValue) {
                int clamped = ClampVolume((int)Math.Round(volume.Value));
                volumeSlider.SetVolume(clamped);
                if (!muted && clamped == 0) muteButton.Icon = IconKind.Muted;
                else if (!muted) muteButton.Icon = IconKind.Volume;
            }
        }

        public void UpdateProgress(double position, double duration, bool isPaused) {
            if (disposed || !Visible) return;
            var host = FindForm();
            if (host != null && host.WindowState == FormWindowState.Minimized) return;

            currentPos = position >= 0 && !Double.IsNaN(position) && !Double.IsInfinity(position) ? position : 0;
            int laidOut = Ui.Time(currentDuration).Length;
            currentDuration = duration > 0 && !Double.IsNaN(duration) && !Double.IsInfinity(duration) ? duration : 0;
            SetPaused(isPaused);

            string nextCur = Ui.Time(currentPos);
            string nextTotal = isLive ? L.T("LIVE") : (currentDuration > 0 ? Ui.Time(currentDuration) : "--:--");
            bool relayout = nextCur.Length != currentTimeLabel.Text.Length || nextTotal.Length != totalTimeLabel.Text.Length || Ui.Time(currentDuration).Length != laidOut;
            if (!seekBar.IsDragging && currentTimeLabel.Text != nextCur) currentTimeLabel.Text = nextCur;
            if (totalTimeLabel.Text != nextTotal) totalTimeLabel.Text = nextTotal;
            seekBar.SetState(currentPos, currentDuration, isLive);
            if (relayout) ArrangeControls();
        }

        public void ApplyTheme() {
            BackColor = Theme.Window;
            ForeColor = Theme.Text;
            channelLabel.ForeColor = Theme.DisabledButtonText;
            titleLabel.ForeColor = Theme.Text;
            currentTimeLabel.ForeColor = Theme.Text;
            totalTimeLabel.ForeColor = Theme.DisabledButtonText;
            seekBar.Invalidate();
            volumeSlider.Invalidate();
            playPauseButton.Invalidate();
            nextButton.Invalidate();
            stopButton.Invalidate();
            muteButton.Invalidate();
            Invalidate();
        }

        public void ApplyFontMetrics(Font font) {
            if (font != null && !Font.Equals(font)) Font = font;
            UpdateTitleFont();
            ApplyLocalizedTooltips();
            ArrangeControls();
        }

        void UpdateTitleFont() {
            var old = titleLabel.Font;
            var bold = new Font(Font, FontStyle.Bold);
            titleLabel.Font = bold;
            if (old != null && !Object.ReferenceEquals(old, Font)) old.Dispose();
        }

        void ApplyLocalizedTooltips() {
            string pauseTip = L.T(paused ? "Resume" : "Pause");
            tips.SetToolTip(playPauseButton, pauseTip);
            playPauseButton.AccessibleName = pauseTip;

            string backTip = L.T("−10 s");
            back10Button.Text = backTip;
            tips.SetToolTip(back10Button, backTip);

            string fwdTip = L.T("+10 s");
            forward10Button.Text = fwdTip;
            tips.SetToolTip(forward10Button, fwdTip);

            string nextTip = L.T("Next in queue");
            tips.SetToolTip(nextButton, nextTip);
            nextButton.AccessibleName = nextTip;

            string stopTip = L.T("Stop");
            tips.SetToolTip(stopButton, stopTip);
            stopButton.AccessibleName = stopTip;

            string muteTip = L.T(muted ? "Unmute" : "Mute");
            tips.SetToolTip(muteButton, muteTip);
            muteButton.AccessibleName = muteTip;

            videoSwitchButton.Text = L.T("Video");
            tips.SetToolTip(videoSwitchButton, L.T("Switch to video"));
            focusPlayerButton.Text = L.T("Player");
            tips.SetToolTip(focusPlayerButton, L.T("Focus player window"));
            onTopCheck.Text = L.T(L.CompactKey("Always on top"));
            tips.SetToolTip(onTopCheck, L.T("Always on top"));
            if (isLive) totalTimeLabel.Text = L.T("LIVE");
        }

        protected override void OnResize(EventArgs e) {
            base.OnResize(e);
            ArrangeControls();
        }

        protected override void OnPaint(PaintEventArgs e) {
            base.OnPaint(e);
            if (ClientSize.Width <= 0 || ClientSize.Height <= 0) return;
            using (var pen = new Pen(Theme.Divider)) {
                e.Graphics.DrawLine(pen, 0, 0, ClientSize.Width - 1, 0);
            }
        }

        void ArrangeControls() {
            if (disposed || playPauseButton == null) return;
            int w = ClientSize.Width;
            int h = ClientSize.Height;
            if (w <= 20 || h <= 20) return;

            int lineH = TextRenderer.MeasureText("Agpq", Font).Height;
            int padX = Math.Max(6, lineH / 2);
            int padY = Math.Max(4, lineH / 4);
            int gap = Math.Max(4, lineH / 4);
            int innerTop = 1 + padY;
            int innerH = Math.Max(20, h - innerTop - padY);
            int btnH = Math.Min(innerH, Math.Max(26, lineH + 8));
            int btnY = innerTop + (innerH - btnH) / 2;

            int backW = Math.Max(btnH + 8, TextRenderer.MeasureText(back10Button.Text, Font).Width + 10);
            int fwdW = Math.Max(btnH + 8, TextRenderer.MeasureText(forward10Button.Text, Font).Width + 10);
            int playW = btnH + 4;
            Button modeButton = audioMode ? videoSwitchButton : focusPlayerButton;
            int modeW = Math.Max(btnH + 14, TextRenderer.MeasureText(modeButton.Text, Font).Width + 14);
            Size checkPref = onTopCheck.GetPreferredSize(Size.Empty);
            int checkW = Math.Max(btnH, checkPref.Width + 2);
            int curTimeW = Math.Max(TextRenderer.MeasureText("0:00", Font).Width, TextRenderer.MeasureText(currentTimeLabel.Text, Font).Width) + 2;
            // Room for any preview up to the end: a wider label during a drag would move the seek bar under the pointer.
            if (!isLive && currentDuration > 0) curTimeW = Math.Max(curTimeW, TextRenderer.MeasureText(Ui.Time(currentDuration), Font).Width + 2);
            int totTimeW = Math.Max(TextRenderer.MeasureText("0:00", Font).Width, TextRenderer.MeasureText(totalTimeLabel.Text, Font).Width) + 2;

            // Narrow scaled windows: give up "on top", then +/-10 s, the time labels and the seek bar,
            // in that order, instead of drawing the two button groups over each other. A seek bar
            // narrower than a button has no track left to drag, so "room" leaves that much for it.
            int skipW = backW + gap + fwdW + gap;
            int timesW = curTimeW + gap + gap + totTimeW;
            int room = w - padX * 2 - (playW + gap + btnH + gap + btnH + gap * 2) - (modeW + gap) - (btnH + gap * 2) - btnH;
            bool showTop = !audioMode && room >= checkW + gap + skipW + timesW;
            bool showSkip = showTop || room >= skipW + timesW;
            bool showTimes = showSkip || room >= timesW;
            bool showSeek = showTimes || room >= 0;
            bool collapsed = !showSkip || (!audioMode && !showTop);

            int x = padX;
            playPauseButton.SetBounds(x, btnY, playW, btnH); x += playW + gap;
            back10Button.Visible = showSkip;
            forward10Button.Visible = showSkip;
            if (showSkip) {
                back10Button.SetBounds(x, btnY, backW, btnH); x += backW + gap;
                forward10Button.SetBounds(x, btnY, fwdW, btnH); x += fwdW + gap;
            }
            nextButton.SetBounds(x, btnY, btnH, btnH); x += btnH + gap;
            stopButton.SetBounds(x, btnY, btnH, btnH); x += btnH + gap * 2;

            int right = w - padX;
            if (audioMode) {
                videoSwitchButton.Visible = true;
                focusPlayerButton.Visible = false;
                onTopCheck.Visible = false;
                right -= modeW;
                videoSwitchButton.SetBounds(right, btnY, modeW, btnH);
                right -= gap;
            } else {
                videoSwitchButton.Visible = false;
                focusPlayerButton.Visible = true;
                onTopCheck.Visible = showTop;
                if (showTop) {
                    int checkH = Math.Min(innerH, Math.Max(btnH - 2, checkPref.Height));
                    right -= checkW;
                    onTopCheck.SetBounds(right, innerTop + (innerH - checkH) / 2, checkW, checkH);
                    right -= gap;
                }

                right -= modeW;
                focusPlayerButton.SetBounds(right, btnY, modeW, btnH);
                right -= gap;
            }

            int volW = Math.Max(52, btnH * 2);
            int sliderH = Math.Max(18, btnH - 2);
            int sliderY = innerTop + (innerH - sliderH) / 2;

            int timeH = Math.Min(innerH, lineH + 4);
            int timeY = innerTop + (innerH - timeH) / 2;

            int minSeekW = Math.Max(54, lineH * 4);
            int thumbH = Math.Max(24, Math.Min(innerH, lineH * 2 + 2));
            int thumbW = (int)Math.Round(thumbH * 16.0 / 9.0);
            int minTrackW = Math.Max(78, lineH * 5);
            int maxTrackW = Math.Max(160, lineH * 14);

            // Reserve mute button to the left of mode buttons
            int muteW = btnH;
            int availWithoutVol = right - muteW - gap - x;
            int minCenterW = (showTimes ? timesW : 0) + minSeekW;

            bool showVol = !collapsed && availWithoutVol >= minCenterW + volW + gap * 2;
            volumeSlider.Visible = showVol;
            if (showVol) {
                right -= volW;
                volumeSlider.SetBounds(right, sliderY, volW, sliderH);
                right -= gap;
            }
            right -= muteW;
            muteButton.SetBounds(right, btnY, muteW, btnH);
            right -= gap * 2;

            int centerRightLimit = right;
            int flexExtra = centerRightLimit - x - minCenterW;
            bool hasTrackText = !String.IsNullOrEmpty(titleLabel.Text);

            int shownTrackW = 0;
            bool showThumb = false;
            bool showText = false;
            if (hasTrackText && flexExtra >= thumbW + minTrackW + gap * 3) {
                showThumb = thumbBox.Image != null;
                showText = true;
                int trackRoom = Math.Min(maxTrackW, Math.Max(minTrackW, (flexExtra - (showThumb ? thumbW + gap : 0)) * 45 / 100));
                shownTrackW = (showThumb ? thumbW + gap : 0) + trackRoom;
            } else if (hasTrackText && flexExtra >= minTrackW + gap * 2) {
                showThumb = false;
                showText = true;
                shownTrackW = Math.Min(maxTrackW, flexExtra - gap * 2);
            }

            thumbBox.Visible = showThumb;
            titleLabel.Visible = showText;
            channelLabel.Visible = showText;

            if (showText && shownTrackW > 0) {
                int trackLeft = centerRightLimit - shownTrackW;
                int tx = trackLeft;
                if (showThumb) {
                    int ty = innerTop + (innerH - thumbH) / 2;
                    thumbBox.SetBounds(tx, ty, thumbW, thumbH);
                    tx += thumbW + gap;
                }
                int textW = Math.Max(10, centerRightLimit - tx);
                int topH = Math.Min(lineH + 2, innerH / 2 + 1);
                int botH = Math.Min(lineH + 2, innerH - topH);
                int blockTop = innerTop + Math.Max(0, (innerH - (topH + botH)) / 2);
                titleLabel.SetBounds(tx, blockTop, textW, topH);
                channelLabel.SetBounds(tx, blockTop + topH, textW, botH);
                centerRightLimit = trackLeft - gap * 2;
            }

            currentTimeLabel.Visible = showTimes;
            totalTimeLabel.Visible = showTimes;
            seekBar.Visible = showSeek;
            if (showTimes) {
                currentTimeLabel.SetBounds(x, timeY, curTimeW, timeH);
                x += curTimeW + gap;
                centerRightLimit -= totTimeW + gap;
            }
            int seekRight = Math.Max(x + 20, centerRightLimit);
            if (showSeek) seekBar.SetBounds(x, sliderY, seekRight - x, sliderH);
            if (showTimes) totalTimeLabel.SetBounds(seekRight + gap, timeY, totTimeW, timeH);
        }

        protected override void Dispose(bool disposing) {
            if (disposing && !disposed) {
                disposed = true;
                tips.Dispose();
                if (thumbBox != null && thumbBox.Image != null) {
                    var old = thumbBox.Image;
                    thumbBox.Image = null;
                    old.Dispose();
                }
                if (titleLabel != null && titleLabel.Font != null && !Object.ReferenceEquals(titleLabel.Font, Font)) {
                    titleLabel.Font.Dispose();
                }
            }
            base.Dispose(disposing);
        }
    }
}
