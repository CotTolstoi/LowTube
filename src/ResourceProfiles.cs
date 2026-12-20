using System;

namespace LowTube {
    public static class ResourceProfiles {
        public const string Eco = "eco";
        public const string Balanced = "balanced";
        public const string Performance = "performance";
        public const string Custom = "custom";
        public static readonly string[] Names = { Eco, Balanced, Performance, Custom };
        public static readonly string[] Presets = { Eco, Balanced, Performance };

        internal sealed class Values {
            public int FeedPreset;
            public bool PreloadNext;
            public int DecodeThreads;
            public string VideoScale;
            public string FrameDrop;
            public string VideoSync;
            public bool D3D11Flip;
            public bool D3D11ZeroCopy;
            public bool VideoDeband;
            public bool VideoInterpolation;
            public bool VideoDeinterlace;
            public bool AudioPitchCorrection;
            public int BufferSeconds;
            public int BufferMiB;
            public int EffectiveBufferMiB;
            public int BackBufferMiB;
            public int BufferStartSeconds;
        }

        static readonly Values EcoValues = new Values {
            FeedPreset = 0,
            PreloadNext = false,
            DecodeThreads = 2,
            VideoScale = "bilinear",
            FrameDrop = "vo",
            VideoSync = "audio",
            D3D11Flip = false,
            D3D11ZeroCopy = false,
            VideoDeband = false,
            VideoInterpolation = false,
            VideoDeinterlace = false,
            AudioPitchCorrection = true,
            BufferSeconds = 30,
            BufferMiB = 32,
            EffectiveBufferMiB = 32,
            BackBufferMiB = 2,
            BufferStartSeconds = 3
        };

        static readonly Values BalancedValues = new Values {
            FeedPreset = 1,
            PreloadNext = true,
            DecodeThreads = 2,
            VideoScale = "bilinear",
            FrameDrop = "vo",
            VideoSync = "audio",
            D3D11Flip = false,
            D3D11ZeroCopy = false,
            VideoDeband = false,
            VideoInterpolation = false,
            VideoDeinterlace = false,
            AudioPitchCorrection = true,
            BufferSeconds = 60,
            BufferMiB = 0,
            EffectiveBufferMiB = 64,
            BackBufferMiB = 4,
            BufferStartSeconds = 3
        };

        static readonly Values PerformanceValues = new Values {
            FeedPreset = 2,
            PreloadNext = true,
            DecodeThreads = 0,
            VideoScale = "bilinear",
            FrameDrop = "vo",
            VideoSync = "audio",
            D3D11Flip = false,
            D3D11ZeroCopy = false,
            VideoDeband = false,
            VideoInterpolation = false,
            VideoDeinterlace = false,
            AudioPitchCorrection = true,
            BufferSeconds = 120,
            BufferMiB = 128,
            EffectiveBufferMiB = 128,
            BackBufferMiB = 32,
            BufferStartSeconds = 3
        };

        public static string LabelKey(string name) {
            string key = (name ?? "").Trim().ToLowerInvariant();
            if (key == Eco) return "Eco";
            if (key == Balanced) return "Balanced";
            if (key == Performance) return "Performance";
            return "Custom";
        }

        internal static Values GetValues(string name) {
            string key = (name ?? "").Trim().ToLowerInvariant();
            if (key == Eco) return EcoValues;
            if (key == Balanced) return BalancedValues;
            if (key == Performance) return PerformanceValues;
            return null;
        }

        public static void Apply(Settings s, string name) {
            if (s == null) return;
            string key = (name ?? "").Trim().ToLowerInvariant();
            var v = GetValues(key);
            if (v == null) {
                s.ResourceProfile = Detect(s);
                return;
            }
            s.FeedPreset = v.FeedPreset;
            s.PreloadNext = v.PreloadNext;
            s.DecodeThreads = v.DecodeThreads;
            s.VideoScale = v.VideoScale;
            s.FrameDrop = v.FrameDrop;
            s.VideoSync = v.VideoSync;
            s.D3D11Flip = v.D3D11Flip;
            s.D3D11ZeroCopy = v.D3D11ZeroCopy;
            s.VideoDeband = v.VideoDeband;
            s.VideoInterpolation = v.VideoInterpolation;
            s.VideoDeinterlace = v.VideoDeinterlace;
            s.AudioPitchCorrection = v.AudioPitchCorrection;
            s.BufferSeconds = v.BufferSeconds;
            s.BufferMiB = v.BufferMiB;
            s.BackBufferMiB = v.BackBufferMiB;
            s.BufferStartSeconds = v.BufferStartSeconds;
            s.ResourceProfile = key;
        }

        public static string Detect(Settings s) {
            if (s == null) return Balanced;
            if (Matches(s, EcoValues)) return Eco;
            if (Matches(s, BalancedValues)) return Balanced;
            if (Matches(s, PerformanceValues)) return Performance;
            return Custom;
        }

        public static void Normalize(Settings s) {
            if (s == null) return;
            s.ResourceProfile = Detect(s);
        }

        static bool Matches(Settings s, Values v) {
            int feed = Math.Max(0, Math.Min(2, s.FeedPreset));
            int threads = Math.Max(0, Math.Min(16, s.DecodeThreads));
            string scale = PlayerTuning.Pick(s.VideoScale, PlayerTuning.Scales, "bilinear");
            string drop = PlayerTuning.Pick(s.FrameDrop, PlayerTuning.Drops, "vo");
            string sync = PlayerTuning.Pick(s.VideoSync, PlayerTuning.Syncs, "audio");
            return feed == v.FeedPreset
                && s.PreloadNext == v.PreloadNext
                && threads == v.DecodeThreads
                && scale == v.VideoScale
                && drop == v.FrameDrop
                && sync == v.VideoSync
                && s.D3D11Flip == v.D3D11Flip
                && s.D3D11ZeroCopy == v.D3D11ZeroCopy
                && s.VideoDeband == v.VideoDeband
                && s.VideoInterpolation == v.VideoInterpolation
                && s.VideoDeinterlace == v.VideoDeinterlace
                && s.AudioPitchCorrection == v.AudioPitchCorrection
                && Rules.CacheSeconds(s) == v.BufferSeconds
                && Rules.CacheMiB(s) == v.EffectiveBufferMiB
                && Rules.BackCacheMiB(s) == v.BackBufferMiB
                && Rules.StartCacheSeconds(s) == v.BufferStartSeconds;
        }
    }
}
