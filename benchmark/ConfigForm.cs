using System;
using System.Collections.Generic;
using System.Drawing;
using System.IO;
using System.Linq;
using System.Windows.Forms;

namespace LowTube {
 public sealed class BenchConfigForm : Form {
  readonly TextBox urlsBox;
  readonly ComboBox presetCombo;
  readonly ComboBox fpsCombo;
  readonly Dictionary<string, CheckBox> codecChecks = new Dictionary<string, CheckBox>(StringComparer.OrdinalIgnoreCase);
  readonly Dictionary<int, CheckBox> heightChecks = new Dictionary<int, CheckBox>();
  readonly Dictionary<string, CheckBox> decoderChecks = new Dictionary<string, CheckBox>(StringComparer.OrdinalIgnoreCase);
  readonly Dictionary<string, CheckBox> rendererChecks = new Dictionary<string, CheckBox>(StringComparer.OrdinalIgnoreCase);
  readonly NumericUpDown secondsBox;
  readonly NumericUpDown warmupBox;
  readonly NumericUpDown repeatsBox;
  readonly CheckBox baselineCheck;
  readonly CheckBox advancedCheck;
  readonly CheckBox resumeCheck;
  readonly Button importButton;
  readonly Label importLabel;
  readonly Label previewLabel;
  readonly Button startButton;
  readonly Button cancelButton;

  string importReportPath = "";
  bool noPause;
  bool updatingControls;

  public BenchOptions ResultOptions { get; private set; }

  public BenchPreset SelectedPreset {
   get { return (BenchPreset)presetCombo.SelectedIndex; }
   set { presetCombo.SelectedIndex = (int)value; }
  }

  public string UrlsText {
   get { return urlsBox.Text; }
   set { urlsBox.Text = value ?? ""; }
  }

  public string PreviewText {
   get { return previewLabel.Text; }
  }

  public BenchConfigForm(BenchOptions initial) {
   var startOptions = (initial ?? BenchOptions.FromPreset(BenchPreset.Full)).Clone();
   importReportPath = startOptions.ImportReportPath ?? "";
   noPause = startOptions.NoPause;

   SuspendLayout();
   Text = "LowTube benchmark — configuration";
   AutoScaleDimensions = new SizeF(96F, 96F);
   AutoScaleMode = AutoScaleMode.Dpi;
   AutoSize = true;
   AutoSizeMode = AutoSizeMode.GrowAndShrink;
   FormBorderStyle = FormBorderStyle.FixedDialog;
   StartPosition = FormStartPosition.CenterScreen;
   MinimizeBox = false;
   MaximizeBox = false;
   Font = new Font("Segoe UI", 9.5F);

   var root = new TableLayoutPanel {
    AutoSize = true,
    AutoSizeMode = AutoSizeMode.GrowAndShrink,
    ColumnCount = 1,
    Padding = new Padding(12),
    Dock = DockStyle.Fill
   };
   root.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));

   // Top row: URLs label + Preset selector
   var topHeader = new TableLayoutPanel {
    AutoSize = true,
    AutoSizeMode = AutoSizeMode.GrowAndShrink,
    ColumnCount = 3,
    Dock = DockStyle.Fill,
    Margin = new Padding(0, 0, 0, 4)
   };
   topHeader.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100F));
   topHeader.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
   topHeader.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));

   var urlsLabel = new Label {
    Text = "YouTube video URLs (one per line):",
    AutoSize = true,
    Anchor = AnchorStyles.Left,
    Margin = new Padding(0, 4, 12, 4)
   };
   var presetLabel = new Label {
    Text = "Preset:",
    AutoSize = true,
    Anchor = AnchorStyles.Right,
    Margin = new Padding(8, 4, 6, 4)
   };
   presetCombo = new ComboBox {
    DropDownStyle = ComboBoxStyle.DropDownList,
    Width = 130,
    Margin = new Padding(0, 0, 0, 2)
   };
   presetCombo.Items.AddRange(new object[] { "Full", "Quick", "Legacy", "Custom" });
   topHeader.Controls.Add(urlsLabel, 0, 0);
   topHeader.Controls.Add(presetLabel, 1, 0);
   topHeader.Controls.Add(presetCombo, 2, 0);
   root.Controls.Add(topHeader);

   urlsBox = new TextBox {
    Multiline = true,
    ScrollBars = ScrollBars.Vertical,
    AcceptsReturn = true,
    Width = 580,
    Height = 68,
    Dock = DockStyle.Fill,
    Margin = new Padding(0, 0, 0, 8)
   };
   root.Controls.Add(urlsBox);

   // Media Filters section
   var filtersGroup = new GroupBox {
    Text = "Media Filters",
    AutoSize = true,
    AutoSizeMode = AutoSizeMode.GrowAndShrink,
    Dock = DockStyle.Fill,
    Padding = new Padding(10, 6, 10, 8),
    Margin = new Padding(0, 0, 0, 8)
   };
   var filtersTable = new TableLayoutPanel {
    AutoSize = true,
    AutoSizeMode = AutoSizeMode.GrowAndShrink,
    ColumnCount = 2,
    Dock = DockStyle.Fill
   };
   filtersTable.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
   filtersTable.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));

   filtersTable.Controls.Add(new Label { Text = "Codecs:", AutoSize = true, Anchor = AnchorStyles.Left, Margin = new Padding(0, 5, 10, 5) }, 0, 0);
   var codecRow = new TableLayoutPanel { AutoSize = true, AutoSizeMode = AutoSizeMode.GrowAndShrink, ColumnCount = 4, Margin = new Padding(0) };
   string[] codecNames = { "h264", "vp9", "av1", "other" };
   string[] codecLabels = { "H.264", "VP9", "AV1", "Other" };
   for (int i = 0; i < codecNames.Length; i++) {
    codecRow.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
    var cb = new CheckBox { Text = codecLabels[i], AutoSize = true, Margin = new Padding(0, 3, 12, 3) };
    cb.CheckedChanged += OnOptionControlChanged;
    codecChecks[codecNames[i]] = cb;
    codecRow.Controls.Add(cb, i, 0);
   }
   filtersTable.Controls.Add(codecRow, 1, 0);

   filtersTable.Controls.Add(new Label { Text = "Qualities:", AutoSize = true, Anchor = AnchorStyles.Left, Margin = new Padding(0, 5, 10, 5) }, 0, 1);
   var heightRow = new TableLayoutPanel { AutoSize = true, AutoSizeMode = AutoSizeMode.GrowAndShrink, ColumnCount = 6, Margin = new Padding(0) };
   for (int i = 0; i < BenchOptions.AllHeights.Length; i++) {
    int h = BenchOptions.AllHeights[i];
    heightRow.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
    var cb = new CheckBox { Text = h + "p", AutoSize = true, Margin = new Padding(0, 3, 10, 3) };
    cb.CheckedChanged += OnOptionControlChanged;
    heightChecks[h] = cb;
    heightRow.Controls.Add(cb, i, 0);
   }
   filtersTable.Controls.Add(heightRow, 1, 1);

   filtersTable.Controls.Add(new Label { Text = "FPS:", AutoSize = true, Anchor = AnchorStyles.Left, Margin = new Padding(0, 5, 10, 3) }, 0, 2);
   fpsCombo = new ComboBox {
    DropDownStyle = ComboBoxStyle.DropDownList,
    Width = 150,
    Margin = new Padding(0, 2, 0, 2)
   };
   fpsCombo.Items.AddRange(new object[] { "All", "<= 30 FPS", "> 30 FPS" });
   fpsCombo.SelectedIndexChanged += OnOptionControlChanged;
   filtersTable.Controls.Add(fpsCombo, 1, 2);

   filtersGroup.Controls.Add(filtersTable);
   root.Controls.Add(filtersGroup);

   // Playback Backend section
   var backendGroup = new GroupBox {
    Text = "Playback Backend",
    AutoSize = true,
    AutoSizeMode = AutoSizeMode.GrowAndShrink,
    Dock = DockStyle.Fill,
    Padding = new Padding(10, 6, 10, 8),
    Margin = new Padding(0, 0, 0, 8)
   };
   var backendTable = new TableLayoutPanel {
    AutoSize = true,
    AutoSizeMode = AutoSizeMode.GrowAndShrink,
    ColumnCount = 2,
    Dock = DockStyle.Fill
   };
   backendTable.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
   backendTable.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));

   var decHeader = new TableLayoutPanel { AutoSize = true, AutoSizeMode = AutoSizeMode.GrowAndShrink, ColumnCount = 1, Margin = new Padding(0, 2, 10, 2) };
   decHeader.Controls.Add(new Label { Text = "Decoders:", AutoSize = true, Margin = new Padding(0, 2, 0, 4) });
   var decButtons = new FlowLayoutPanel { AutoSize = true, AutoSizeMode = AutoSizeMode.GrowAndShrink, WrapContents = false, Margin = new Padding(0) };
   var allDecBtn = new Button { Text = "All", AutoSize = true, AutoSizeMode = AutoSizeMode.GrowAndShrink, Padding = new Padding(6, 1, 6, 1), Margin = new Padding(0, 0, 4, 0) };
   allDecBtn.Click += delegate { SetDecoderSet(BenchOptions.AllDecoders); };
   var hwDecBtn = new Button { Text = "HW only", AutoSize = true, AutoSizeMode = AutoSizeMode.GrowAndShrink, Padding = new Padding(6, 1, 6, 1), Margin = new Padding(0) };
   hwDecBtn.Click += delegate { SetDecoderSet(BenchOptions.HwOnlyDecoders); };
   decButtons.Controls.Add(allDecBtn);
   decButtons.Controls.Add(hwDecBtn);
   decHeader.Controls.Add(decButtons);
   backendTable.Controls.Add(decHeader, 0, 0);

   var decGrid = new TableLayoutPanel { AutoSize = true, AutoSizeMode = AutoSizeMode.GrowAndShrink, ColumnCount = 3, RowCount = 3, Margin = new Padding(0) };
   for (int c = 0; c < 3; c++) decGrid.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
   for (int i = 0; i < BenchOptions.AllDecoders.Length; i++) {
    string dec = BenchOptions.AllDecoders[i];
    var cb = new CheckBox { Text = dec, AutoSize = true, Margin = new Padding(0, 2, 14, 2) };
    cb.CheckedChanged += OnOptionControlChanged;
    decoderChecks[dec] = cb;
    decGrid.Controls.Add(cb, i % 3, i / 3);
   }
   backendTable.Controls.Add(decGrid, 1, 0);

   backendTable.Controls.Add(new Label { Text = "Renderers:", AutoSize = true, Anchor = AnchorStyles.Left, Margin = new Padding(0, 6, 10, 2) }, 0, 1);
   var renRow = new TableLayoutPanel { AutoSize = true, AutoSizeMode = AutoSizeMode.GrowAndShrink, ColumnCount = 2, Margin = new Padding(0, 3, 0, 0) };
   for (int i = 0; i < BenchOptions.AllRenderers.Length; i++) {
    string ren = BenchOptions.AllRenderers[i];
    renRow.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
    var cb = new CheckBox { Text = ren, AutoSize = true, Margin = new Padding(0, 2, 16, 2) };
    cb.CheckedChanged += OnOptionControlChanged;
    rendererChecks[ren] = cb;
    renRow.Controls.Add(cb, i, 0);
   }
   backendTable.Controls.Add(renRow, 1, 1);

   backendGroup.Controls.Add(backendTable);
   root.Controls.Add(backendGroup);

   // Run Parameters section
   var runGroup = new GroupBox {
    Text = "Run Parameters",
    AutoSize = true,
    AutoSizeMode = AutoSizeMode.GrowAndShrink,
    Dock = DockStyle.Fill,
    Padding = new Padding(10, 6, 10, 8),
    Margin = new Padding(0, 0, 0, 8)
   };
   var runTable = new TableLayoutPanel {
    AutoSize = true,
    AutoSizeMode = AutoSizeMode.GrowAndShrink,
    ColumnCount = 1,
    Dock = DockStyle.Fill
   };
   runTable.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));

   var numRow = new TableLayoutPanel { AutoSize = true, AutoSizeMode = AutoSizeMode.GrowAndShrink, ColumnCount = 6, Margin = new Padding(0, 0, 0, 4) };
   for (int i = 0; i < 6; i++) numRow.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
   secondsBox = new NumericUpDown { Minimum = 10, Maximum = 120, Width = 64, Margin = new Padding(0, 0, 14, 0) };
   warmupBox = new NumericUpDown { Minimum = 0, Maximum = 10, Width = 58, Margin = new Padding(0, 0, 14, 0) };
   repeatsBox = new NumericUpDown { Minimum = 1, Maximum = 3, Width = 56, Margin = new Padding(0) };
   secondsBox.ValueChanged += OnOptionControlChanged;
   warmupBox.ValueChanged += OnOptionControlChanged;
   repeatsBox.ValueChanged += OnOptionControlChanged;
   numRow.Controls.Add(new Label { Text = "Seconds:", AutoSize = true, Anchor = AnchorStyles.Left, Margin = new Padding(0, 4, 6, 4) }, 0, 0);
   numRow.Controls.Add(secondsBox, 1, 0);
   numRow.Controls.Add(new Label { Text = "Warm-up (s):", AutoSize = true, Anchor = AnchorStyles.Left, Margin = new Padding(0, 4, 6, 4) }, 2, 0);
   numRow.Controls.Add(warmupBox, 3, 0);
   numRow.Controls.Add(new Label { Text = "Repeats:", AutoSize = true, Anchor = AnchorStyles.Left, Margin = new Padding(0, 4, 6, 4) }, 4, 0);
   numRow.Controls.Add(repeatsBox, 5, 0);
   runTable.Controls.Add(numRow);

   var flagsRow = new TableLayoutPanel { AutoSize = true, AutoSizeMode = AutoSizeMode.GrowAndShrink, ColumnCount = 3, Margin = new Padding(0, 2, 0, 4) };
   for (int i = 0; i < 3; i++) flagsRow.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
   baselineCheck = new CheckBox { Text = "Include baseline", AutoSize = true, Margin = new Padding(0, 2, 12, 2) };
   advancedCheck = new CheckBox { Text = "Advanced sweep (25 variants)", AutoSize = true, Margin = new Padding(0, 2, 12, 2) };
   resumeCheck = new CheckBox { Text = "Resume checkpoint", AutoSize = true, Margin = new Padding(0, 2, 0, 2) };
   baselineCheck.CheckedChanged += OnOptionControlChanged;
   advancedCheck.CheckedChanged += OnOptionControlChanged;
   resumeCheck.CheckedChanged += OnOptionControlChanged;
   flagsRow.Controls.Add(baselineCheck, 0, 0);
   flagsRow.Controls.Add(advancedCheck, 1, 0);
   flagsRow.Controls.Add(resumeCheck, 2, 0);
   runTable.Controls.Add(flagsRow);

   var importRow = new TableLayoutPanel { AutoSize = true, AutoSizeMode = AutoSizeMode.GrowAndShrink, ColumnCount = 2, Margin = new Padding(0, 2, 0, 0) };
   importRow.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
   importRow.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
   importButton = new Button { Text = "Import legacy report...", AutoSize = true, AutoSizeMode = AutoSizeMode.GrowAndShrink, Padding = new Padding(8, 2, 8, 2), Margin = new Padding(0, 0, 10, 0) };
   importButton.Click += OnImportClick;
   importLabel = new Label {
    Text = String.IsNullOrEmpty(importReportPath) ? "No legacy report selected" : Path.GetFileName(importReportPath),
    AutoSize = true,
    Anchor = AnchorStyles.Left,
    Margin = new Padding(0, 4, 0, 4)
   };
   importRow.Controls.Add(importButton, 0, 0);
   importRow.Controls.Add(importLabel, 1, 0);
   runTable.Controls.Add(importRow);

   runGroup.Controls.Add(runTable);
   root.Controls.Add(runGroup);

   // Bottom row: preview + Start / Cancel
   var bottomRow = new TableLayoutPanel {
    AutoSize = true,
    AutoSizeMode = AutoSizeMode.GrowAndShrink,
    ColumnCount = 3,
    Dock = DockStyle.Fill,
    Margin = new Padding(0, 2, 0, 0)
   };
   bottomRow.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100F));
   bottomRow.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
   bottomRow.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));

   previewLabel = new Label {
    AutoSize = true,
    Anchor = AnchorStyles.Left,
    Margin = new Padding(0, 6, 12, 6)
   };
   startButton = new Button {
    Text = "Start",
    AutoSize = true,
    AutoSizeMode = AutoSizeMode.GrowAndShrink,
    Padding = new Padding(14, 4, 14, 4),
    Margin = new Padding(0, 0, 8, 0)
   };
   startButton.Click += OnStartClick;
   cancelButton = new Button {
    Text = "Cancel",
    AutoSize = true,
    AutoSizeMode = AutoSizeMode.GrowAndShrink,
    Padding = new Padding(12, 4, 12, 4),
    DialogResult = DialogResult.Cancel,
    Margin = new Padding(0)
   };

   bottomRow.Controls.Add(previewLabel, 0, 0);
   bottomRow.Controls.Add(startButton, 1, 0);
   bottomRow.Controls.Add(cancelButton, 2, 0);
   root.Controls.Add(bottomRow);

   Controls.Add(root);
   AcceptButton = startButton;
   CancelButton = cancelButton;

   presetCombo.SelectedIndexChanged += OnPresetChanged;
   ApplyOptionsToControls(startOptions);
   ResumeLayout(false);
   PerformLayout();
  }

  public void SetCodecChecked(string codec, bool isChecked) {
   CheckBox cb;
   if (codecChecks.TryGetValue(codec, out cb)) cb.Checked = isChecked;
  }

  public void SetHeightChecked(int height, bool isChecked) {
   CheckBox cb;
   if (heightChecks.TryGetValue(height, out cb)) cb.Checked = isChecked;
  }

  public void SetDecoderChecked(string decoder, bool isChecked) {
   CheckBox cb;
   if (decoderChecks.TryGetValue(decoder, out cb)) cb.Checked = isChecked;
  }

  public void SetRendererChecked(string renderer, bool isChecked) {
   CheckBox cb;
   if (rendererChecks.TryGetValue(renderer, out cb)) cb.Checked = isChecked;
  }

  public BenchOptions BuildOptions() {
   var o = new BenchOptions();
   o.Urls = (urlsBox.Text ?? "")
    .Split(new[] { '\r', '\n' }, StringSplitOptions.RemoveEmptyEntries)
    .Select(x => x.Trim())
    .Where(x => x.Length > 0)
    .ToList();
   o.Codecs = codecChecks.Where(kv => kv.Value.Checked).Select(kv => kv.Key).ToList();
   o.Heights = heightChecks.Where(kv => kv.Value.Checked).Select(kv => kv.Key).OrderBy(h => h).ToList();
   o.FpsMode = fpsCombo.SelectedIndex == 1 ? BenchFpsMode.Max30 : (fpsCombo.SelectedIndex == 2 ? BenchFpsMode.HighFps : BenchFpsMode.All);
   o.Decoders = decoderChecks.Where(kv => kv.Value.Checked).Select(kv => kv.Key).ToList();
   o.Renderers = rendererChecks.Where(kv => kv.Value.Checked).Select(kv => kv.Key).ToList();
   o.Seconds = (int)secondsBox.Value;
   o.WarmupSeconds = (int)warmupBox.Value;
   o.Repeats = (int)repeatsBox.Value;
   o.IncludeBaseline = baselineCheck.Checked;
   o.AdvancedSweep = advancedCheck.Checked;
   o.Resume = resumeCheck.Checked;
   o.ImportReportPath = importReportPath;
   o.NoPause = noPause;
   o.Preset = o.DetectPreset();
   return o;
  }

  void SetDecoderSet(string[] decoders) {
   var set = new HashSet<string>(decoders, StringComparer.OrdinalIgnoreCase);
   updatingControls = true;
   try {
    foreach (var kv in decoderChecks) kv.Value.Checked = set.Contains(kv.Key);
   } finally {
    updatingControls = false;
   }
   SyncPresetAndPreview();
  }

  void ApplyOptionsToControls(BenchOptions o) {
   updatingControls = true;
   try {
    urlsBox.Text = String.Join(Environment.NewLine, o.Urls.ToArray());
    foreach (var kv in codecChecks) kv.Value.Checked = o.Codecs.Contains(kv.Key, StringComparer.OrdinalIgnoreCase);
    foreach (var kv in heightChecks) kv.Value.Checked = o.Heights.Contains(kv.Key);
    fpsCombo.SelectedIndex = o.FpsMode == BenchFpsMode.Max30 ? 1 : (o.FpsMode == BenchFpsMode.HighFps ? 2 : 0);
    foreach (var kv in decoderChecks) kv.Value.Checked = o.Decoders.Contains(kv.Key, StringComparer.OrdinalIgnoreCase);
    foreach (var kv in rendererChecks) kv.Value.Checked = o.Renderers.Contains(kv.Key, StringComparer.OrdinalIgnoreCase);
    secondsBox.Value = Math.Max(secondsBox.Minimum, Math.Min(secondsBox.Maximum, o.Seconds));
    warmupBox.Value = Math.Max(warmupBox.Minimum, Math.Min(warmupBox.Maximum, o.WarmupSeconds));
    repeatsBox.Value = Math.Max(repeatsBox.Minimum, Math.Min(repeatsBox.Maximum, o.Repeats));
    baselineCheck.Checked = o.IncludeBaseline;
    advancedCheck.Checked = o.AdvancedSweep;
    resumeCheck.Checked = o.Resume;
    presetCombo.SelectedIndex = (int)o.DetectPreset();
   } finally {
    updatingControls = false;
   }
   UpdatePreview(o);
  }

  void OnPresetChanged(object sender, EventArgs e) {
   if (updatingControls) return;
   var chosen = (BenchPreset)presetCombo.SelectedIndex;
   if (chosen == BenchPreset.Custom) {
    UpdatePreview(BuildOptions());
    return;
   }
   var current = BuildOptions();
   var next = BenchOptions.FromPreset(chosen);
   next.Urls = current.Urls;
   next.Resume = current.Resume;
   next.ImportReportPath = current.ImportReportPath;
   next.NoPause = current.NoPause;
   ApplyOptionsToControls(next);
  }

  void OnOptionControlChanged(object sender, EventArgs e) {
   if (updatingControls) return;
   SyncPresetAndPreview();
  }

  void SyncPresetAndPreview() {
   var o = BuildOptions();
   updatingControls = true;
   try {
    presetCombo.SelectedIndex = (int)o.DetectPreset();
   } finally {
    updatingControls = false;
   }
   UpdatePreview(o);
  }

  void UpdatePreview(BenchOptions o) {
   int baseCases = o.CompatiblePairCount() + (o.IncludeBaseline ? 1 : 0);
   previewLabel.Text = String.Format(
    "{0} codecs, {1} tiers, {2} dec x {3} ren ({4} cases{5}), {6}s+{7}s x{8}",
    o.Codecs.Count,
    o.Heights.Count,
    o.Decoders.Count,
    o.Renderers.Count,
    baseCases,
    o.AdvancedSweep ? "+adv" : "",
    o.Seconds,
    o.WarmupSeconds,
    o.Repeats
   );
  }

  void OnImportClick(object sender, EventArgs e) {
   using (var dialog = new OpenFileDialog { Filter = "Benchmark report (*.txt)|*.txt" }) {
    if (dialog.ShowDialog(this) == DialogResult.OK) {
     importReportPath = dialog.FileName;
     importLabel.Text = Path.GetFileName(importReportPath);
    }
   }
  }

  void OnStartClick(object sender, EventArgs e) {
   try {
    var built = BuildOptions();
    built.Validate(true);
    ResultOptions = built;
    DialogResult = DialogResult.OK;
    Close();
   } catch (Exception ex) {
    MessageBox.Show(this, ex.Message, "LowTube benchmark", MessageBoxButtons.OK, MessageBoxIcon.Information);
   }
  }
 }
}
