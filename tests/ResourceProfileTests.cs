using System;
using System.Collections.Generic;
using System.Linq;
using System.Reflection;
using System.Windows.Forms;
using LowTube;

public static class ResourceProfileTests {
    static int count;
    static void Check(bool ok, string name) {
        if (!ok) throw new Exception("FAIL: " + name);
        count++;
        Console.WriteLine("PASS: " + name);
    }

    static List<Control> AllControls(Control root) {
        var list = new List<Control>();
        foreach (Control c in root.Controls) {
            list.Add(c);
            list.AddRange(AllControls(c));
        }
        return list;
    }

    [STAThread]
    public static int Main() {
        try {
            Run();
            Console.WriteLine("TOTAL: " + count + " resource profile checks passed");
            return 0;
        } catch (Exception e) {
            Console.Error.WriteLine(e);
            return 1;
        }
    }

    static void Run() {
        L.Set("en");

        // 1. Balanced matches LowTube v1.0.0 defaults exactly
        var defaults = new Settings();
        Check(ResourceProfiles.Detect(defaults) == ResourceProfiles.Balanced, "fresh Settings detects as balanced");
        var balanced = new Settings();
        ResourceProfiles.Apply(balanced, ResourceProfiles.Balanced);
        Check(balanced.ResourceProfile == ResourceProfiles.Balanced
            && balanced.FeedPreset == 1
            && balanced.PreloadNext
            && balanced.DecodeThreads == 2
            && balanced.VideoScale == "bilinear"
            && balanced.FrameDrop == "vo"
            && balanced.VideoSync == "audio"
            && !balanced.D3D11Flip && !balanced.D3D11ZeroCopy
            && !balanced.VideoDeband && !balanced.VideoInterpolation && !balanced.VideoDeinterlace
            && balanced.AudioPitchCorrection
            && balanced.BufferSeconds == 60
            && balanced.BufferMiB == 0
            && Rules.CacheMiB(balanced) == 64
            && balanced.BackBufferMiB == 4
            && balanced.BufferStartSeconds == 3,
            "Balanced profile matches v1.0.0 defaults exactly");

        // 2. Eco matrix
        var eco = new Settings();
        ResourceProfiles.Apply(eco, ResourceProfiles.Eco);
        Check(eco.ResourceProfile == ResourceProfiles.Eco
            && eco.FeedPreset == 0
            && !eco.PreloadNext
            && eco.DecodeThreads == 2
            && eco.VideoScale == "bilinear"
            && eco.FrameDrop == "vo"
            && eco.VideoSync == "audio"
            && !eco.D3D11Flip && !eco.D3D11ZeroCopy
            && !eco.VideoDeband && !eco.VideoInterpolation && !eco.VideoDeinterlace
            && eco.AudioPitchCorrection
            && eco.BufferSeconds == 30
            && eco.BufferMiB == 32
            && eco.BackBufferMiB == 2
            && eco.BufferStartSeconds == 3
            && ResourceProfiles.Detect(eco) == ResourceProfiles.Eco,
            "Eco profile applies exact matrix and detects as eco");

        // 3. Performance matrix
        var perf = new Settings();
        ResourceProfiles.Apply(perf, ResourceProfiles.Performance);
        Check(perf.ResourceProfile == ResourceProfiles.Performance
            && perf.FeedPreset == 2
            && perf.PreloadNext
            && perf.DecodeThreads == 0
            && perf.VideoScale == "bilinear"
            && perf.FrameDrop == "vo"
            && perf.VideoSync == "audio"
            && !perf.D3D11Flip && !perf.D3D11ZeroCopy
            && !perf.VideoDeband && !perf.VideoInterpolation && !perf.VideoDeinterlace
            && perf.AudioPitchCorrection
            && perf.BufferSeconds == 120
            && perf.BufferMiB == 128
            && perf.BackBufferMiB == 32
            && perf.BufferStartSeconds == 3
            && ResourceProfiles.Detect(perf) == ResourceProfiles.Performance,
            "Performance profile applies exact matrix and detects as performance");

        // 4. Switching profiles preserves non-governed user preferences
        var user = new Settings {
            Height = 1080,
            H264 = false,
            Fps30 = false,
            Decoder = "dxva2",
            Renderer = "d3d11",
            Language = "uk",
            Theme = "dark",
            Auth = "saved",
            AuthMedia = true
        };
        ResourceProfiles.Apply(user, ResourceProfiles.Eco);
        ResourceProfiles.Apply(user, ResourceProfiles.Performance);
        Check(user.Height == 1080 && !user.H264 && !user.Fps30
            && user.Decoder == "dxva2" && user.Renderer == "d3d11"
            && user.Language == "uk" && user.Theme == "dark"
            && user.Auth == "saved" && user.AuthMedia,
            "Apply preserves Height, H264, Fps30, Decoder, Renderer, Language, Theme, Auth, AuthMedia");

        // 5. Backward compatibility: old settings.json without ResourceProfile
        var oldDefault = Json.Serializer().Deserialize<Settings>("{\"Height\":480}");
        ResourceProfiles.Normalize(oldDefault);
        Check(oldDefault.Height == 480 && oldDefault.ResourceProfile == ResourceProfiles.Balanced,
            "old settings.json without ResourceProfile normalizes to balanced");

        var oldTweaked = Json.Serializer().Deserialize<Settings>("{\"Language\":\"uk\",\"BufferSeconds\":120,\"Decoder\":\"no\"}");
        ResourceProfiles.Normalize(oldTweaked);
        Check(oldTweaked.Language == "uk" && oldTweaked.BufferSeconds == 120 && oldTweaked.Decoder == "no"
            && oldTweaked.ResourceProfile == ResourceProfiles.Custom,
            "old settings.json with manual tweaks normalizes to custom without resetting values");

        // 6. Invalid / stale stored ResourceProfile normalized from governed fields
        var invalidName = new Settings { ResourceProfile = "turbo" };
        ResourceProfiles.Normalize(invalidName);
        Check(invalidName.ResourceProfile == ResourceProfiles.Balanced,
            "invalid stored profile name normalizes to balanced");

        var staleEco = new Settings { ResourceProfile = ResourceProfiles.Eco, VideoDeband = true };
        ResourceProfiles.Normalize(staleEco);
        Check(staleEco.ResourceProfile == ResourceProfiles.Custom && staleEco.VideoDeband,
            "stale stored profile name normalizes to custom without clearing user tweak");

        // 7. Effective BufferMiB=0 migration (60s -> 64 MiB) matches balanced
        var effectiveMiB = new Settings { BufferSeconds = 60, BufferMiB = 0, BackBufferMiB = 4, BufferStartSeconds = 3 };
        Check(ResourceProfiles.Detect(effectiveMiB) == ResourceProfiles.Balanced,
            "BufferMiB=0 with BufferSeconds=60 matches balanced via effective 64 MiB");

        // 8. Serialization round-trip stability
        foreach (string name in new[] { ResourceProfiles.Eco, ResourceProfiles.Balanced, ResourceProfiles.Performance }) {
            var s = new Settings();
            ResourceProfiles.Apply(s, name);
            string json = Json.Serializer().Serialize(s);
            var round = Json.Serializer().Deserialize<Settings>(json);
            ResourceProfiles.Normalize(round);
            Check(round.ResourceProfile == name && ResourceProfiles.Detect(round) == name,
                "round-trip serialization preserves profile: " + name);
        }

        // 9. Canonical values decoupled from EN/UK/RU localized labels
        foreach (string lang in new[] { "en", "uk", "ru" }) {
            L.Set(lang);
            using (var form = new VideoSettingsForm(new Settings(), 1.0)) {
                Check(!form.IsHandleCreated, "VideoSettingsForm stays hidden in " + lang);
                var all = AllControls(form);
                var profileCombo = all.OfType<ComboBox>().First(c => c.Items.Count == 4);
                var feedCombo = all.OfType<ComboBox>().First(c => c.Items.Count == 3 && c.Width == 350);
                var preloadCheck = all.OfType<CheckBox>().First(c => c.Text == L.T("Prepare selected and upcoming videos"));
                var debandCheck = all.OfType<CheckBox>().First(c => c.Text == L.T("Debanding"));
                var buffer = all.OfType<BufferEditor>().First();
                var applyBtn = (Button)form.AcceptButton;

                Check(profileCombo.SelectedIndex == 1 && (string)profileCombo.SelectedItem == L.T("Balanced"),
                    "initial profile ComboBox shows localized Balanced in " + lang);

                // Select Eco -> updates all controls live
                profileCombo.SelectedIndex = 0;
                Check(feedCombo.SelectedIndex == 0 && !preloadCheck.Checked && buffer.Snapshot().BufferSeconds == 30 && buffer.Snapshot().BufferMiB == 32 && buffer.Snapshot().BackBufferMiB == 2,
                    "selecting Eco updates feed, preload, and buffer controls live in " + lang);

                // Select Performance -> updates all controls live
                profileCombo.SelectedIndex = 2;
                Check(feedCombo.SelectedIndex == 2 && preloadCheck.Checked && buffer.Snapshot().BufferSeconds == 120 && buffer.Snapshot().BufferMiB == 128 && buffer.Snapshot().BackBufferMiB == 32,
                    "selecting Performance updates feed, preload, and buffer controls live in " + lang);

                // Manual tweak switches selector to Custom without loop
                int events = 0;
                profileCombo.SelectedIndexChanged += delegate { events++; };
                debandCheck.Checked = true;
                Check(profileCombo.SelectedIndex == 3 && events == 1,
                    "manual control tweak switches profile to Custom in 1 event (no loop) in " + lang);

                // Reverting tweak restores Performance
                debandCheck.Checked = false;
                Check(profileCombo.SelectedIndex == 2,
                    "reverting manual tweak restores matching preset in " + lang);

                // Apply writes canonical ResourceProfile regardless of UI language
                profileCombo.SelectedIndex = 0;
                typeof(Control).GetMethod("OnClick", BindingFlags.Instance | BindingFlags.NonPublic).Invoke(applyBtn, new object[] { EventArgs.Empty });
                Check(form.Selection != null
                    && form.Selection.ResourceProfile == ResourceProfiles.Eco
                    && form.Selection.FeedPreset == 0
                    && !form.Selection.PreloadNext
                    && form.Selection.BufferSeconds == 30,
                    "Apply writes canonical eco value regardless of UI language (" + lang + ")");
            }
        }
        L.Set("en");
    }
}
