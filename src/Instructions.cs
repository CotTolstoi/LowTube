using System.ComponentModel;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Windows.Forms;

namespace LowTube {
    public static class Instructions {
        public static string Resolve(string root, string language) {
            string file = "README_" + Suffix(language);
            return FirstExisting(root, Path.Combine("docs", file), file, "README.md");
        }

        internal static string ResolveGoogleSignIn(string root, string language) {
            string file = "GOOGLE_SIGN_IN_" + Suffix(language);
            return FirstExisting(root, Path.Combine("docs", "legacy", file), file);
        }

        static string Suffix(string language) { return (language == "uk" ? "UK" : language == "ru" ? "RU" : "EN") + ".txt"; }

        static string FirstExisting(string root, params string[] candidates) {
            foreach (string relative in candidates) {
                string path = Path.Combine(root, relative);
                if (File.Exists(path)) return path;
            }
            return null;
        }

        internal static void Open(Form owner) {
            string path = Resolve(Paths.Root, L.Language);
            if (path != null) {
                try {
                    using (Process.Start(new ProcessStartInfo(path) { UseShellExecute = true })) { }
                    return;
                } catch (Win32Exception) { }
            }
            using (var help = new Form {
                Text = L.T("Open instructions"), StartPosition = FormStartPosition.CenterParent,
                ClientSize = new Size(430, 180), Font = owner.Font,
                MinimizeBox = false, MaximizeBox = false, FormBorderStyle = FormBorderStyle.FixedDialog,
                Padding = new Padding(12)
            }) {
                help.SuspendLayout();
                var guide = new TextBox { ReadOnly = true, Multiline = true, Dock = DockStyle.Fill,
                    ScrollBars = ScrollBars.Vertical, Text = L.T("Close LowTube and run SETUP.cmd to install or refresh components.\r\nStart LowTube with START.cmd. Search YouTube or paste a video link, then select Play.") };
                var close = Ui.Button("Close", help.Close);
                close.Dock = DockStyle.Right;
                var footer = new Panel { Dock = DockStyle.Bottom, Height = 38, Padding = new Padding(0, 6, 0, 0) };
                footer.Controls.Add(close);
                help.Controls.Add(guide);
                help.Controls.Add(footer);
                help.AcceptButton = close;
                help.CancelButton = close;
                Ui.Attach(help);
                help.AutoScaleDimensions = new SizeF(96F, 96F);
                help.AutoScaleMode = AutoScaleMode.Dpi;
                help.ResumeLayout(false);
                help.PerformLayout();
                help.ShowDialog(owner);
            }
        }
    }
}
