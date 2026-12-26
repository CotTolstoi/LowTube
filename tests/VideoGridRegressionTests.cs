using System;
using System.Collections.Generic;
using System.Drawing;
using System.Drawing.Imaging;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.Sockets;
using System.Reflection;
using System.Text;
using System.Threading;
using System.Windows.Forms;
using LowTube;

// Thumbnail requests are redirected to a loopback server; nothing here reaches the network.
static class VideoGridRegressionTests {
    const BindingFlags Hidden = BindingFlags.Instance | BindingFlags.NonPublic;

    static void Check(bool ok, string name) {
        if (!ok) throw new Exception("FAIL: " + name);
        Console.WriteLine("PASS: " + name);
    }

    // Answers every request with the current Status; Status 0 drops the connection.
    sealed class ImageServer : IWebRequestCreate, IDisposable {
        readonly TcpListener listener = new TcpListener(IPAddress.Loopback, 0);
        readonly byte[] image;
        int requests;
        public volatile int Status = 200;
        public int Requests { get { return Thread.VolatileRead(ref requests); } }

        public ImageServer() {
            using (var bitmap = new Bitmap(320, 180))
            using (var data = new MemoryStream()) {
                bitmap.Save(data, ImageFormat.Jpeg);
                image = data.ToArray();
            }
            listener.Start();
            new Thread(Accept) { IsBackground = true }.Start();
        }
        public WebRequest Create(Uri uri) {
            Interlocked.Increment(ref requests);
            var request = (HttpWebRequest)WebRequest.Create("http://127.0.0.1:" + ((IPEndPoint)listener.LocalEndpoint).Port + uri.AbsolutePath);
            request.Proxy = null;
            request.KeepAlive = false;
            return request;
        }
        void Accept() {
            while (true) {
                TcpClient client;
                try { client = listener.AcceptTcpClient(); } catch (Exception) { return; }
                ThreadPool.QueueUserWorkItem(delegate { Answer(client); });
            }
        }
        void Answer(TcpClient client) {
            try {
                using (client)
                using (var stream = client.GetStream()) {
                    if (Status == 0) { client.Client.LingerState = new LingerOption(true, 0); return; }
                    var reader = new StreamReader(stream, Encoding.ASCII);
                    while (!String.IsNullOrEmpty(reader.ReadLine())) { }
                    byte[] body = Status == 200 ? image : new byte[0];
                    byte[] head = Encoding.ASCII.GetBytes("HTTP/1.1 " + Status + " Test\r\nContent-Type: image/jpeg\r\nConnection: close\r\nContent-Length: " + body.Length + "\r\n\r\n");
                    stream.Write(head, 0, head.Length);
                    stream.Write(body, 0, body.Length);
                }
            } catch (Exception) { }
        }
        public void Dispose() { listener.Stop(); }
    }

    static ImageServer server;

    static T Field<T>(object target, string name) { return (T)target.GetType().GetField(name, Hidden).GetValue(target); }

    static List<Video> Videos(int count) {
        return Enumerable.Range(0, count).Select(i => new Video {
            Id = "synth" + i.ToString("D6"), Title = "Synthetic " + i, Channel = "Channel", Duration = "1:00",
            Url = "https://www.youtube.com/watch?v=synth" + i.ToString("D6")
        }).ToList();
    }

    static void Repaint(VideoGrid grid) {
        using (var surface = new Bitmap(grid.Width, grid.Height))
        using (var g = Graphics.FromImage(surface))
        using (var e = new PaintEventArgs(g, grid.ClientRectangle))
            typeof(VideoGrid).GetMethod("OnPaint", Hidden).Invoke(grid, new object[] { e });
    }

    static void Settle(VideoGrid grid) {
        var limit = DateTime.UtcNow.AddSeconds(60);
        while (Field<HashSet<string>>(grid, "pending").Count > 0 || Field<HashSet<string>>(grid, "avatarPending").Count > 0) {
            if (DateTime.UtcNow > limit) throw new Exception("FAIL: thumbnail requests did not finish");
            Application.DoEvents();
            Thread.Sleep(5);
        }
        if (!(SynchronizationContext.Current is WindowsFormsSynchronizationContext)) throw new Exception("FAIL: grid downloads must complete on the UI thread");
    }

    static int RequestsAfterRepaint(VideoGrid grid) {
        int before = server.Requests;
        Repaint(grid);
        Settle(grid);
        return server.Requests - before;
    }

    static void ThumbnailCacheFitsViewport() {
        server.Status = 200;
        using (var font = new Font("Segoe UI", 9f))
        using (var grid = new VideoGrid { Size = new Size(3840, 2000), Font = font }) {
            var images = Field<Dictionary<string, Image>>(grid, "images");
            var handle = grid.Handle; // Scrolling needs a window; the grid is never shown.
            grid.SetVideos(Videos(200));
            int visible = RequestsAfterRepaint(grid);
            Check(visible > 64, "a 3840x2000 grid shows more than 64 cards (" + visible + ")");
            Check(images.Count == visible, "every visible thumbnail stays cached (" + images.Count + "/" + visible + ")");
            Check(RequestsAfterRepaint(grid) == 0, "a second full repaint downloads no visible thumbnail again");

            grid.AutoScrollPosition = new Point(0, 100000);
            Check(RequestsAfterRepaint(grid) > 0 && images.Count <= visible + 20 && RequestsAfterRepaint(grid) == 0,
                "scrolling a large grid keeps the cache bounded to one viewport (" + images.Count + ")");

            grid.Size = new Size(1000, 700);
            grid.SetVideos(Videos(25));
            Check(RequestsAfterRepaint(grid) > 0 && images.Count <= 64, "the cache shrinks back to 64 images after the window gets smaller");
        }
    }

    // Moves the retry time of every recorded transient failure into the past.
    static void PassRetryDelay(VideoGrid grid) {
        foreach (string name in new[] { "failed", "avatarFailed" }) {
            var times = typeof(VideoGrid).GetField(name, Hidden).GetValue(grid) as Dictionary<string, DateTime>;
            if (times == null) continue; // The old permanent sets have no delay to pass.
            foreach (string key in times.Keys.ToList())
                if (times[key] != DateTime.MaxValue) times[key] = DateTime.UtcNow.AddSeconds(-1);
        }
    }

    static void FailedThumbnailsRetry() {
        using (var font = new Font("Segoe UI", 9f))
        using (var grid = new VideoGrid { Size = new Size(1100, 700), Font = font }) {
            var images = Field<Dictionary<string, Image>>(grid, "images");
            var avatars = Field<ChannelAvatarCache>(grid, "avatarCache");
            foreach (int status in new[] { 0, 503, 429 }) {
                var rows = Videos(6);
                foreach (var video in rows) {
                    video.Id = "s" + status.ToString("D3") + video.Id.Substring(4);
                    video.ChannelAvatarUrl = "https://avatar.invalid/" + status + "/" + video.Id;
                }
                int cached = images.Count, cachedAvatars = avatars.Count;
                server.Status = status;
                grid.SetVideos(rows);
                string label = status == 0 ? "a dropped connection" : "HTTP " + status;
                Check(RequestsAfterRepaint(grid) == 12 && images.Count == cached && avatars.Count == cachedAvatars, label + " leaves placeholders");
                server.Status = 200;
                Check(RequestsAfterRepaint(grid) == 0, label + " is not retried on every repaint");
                PassRetryDelay(grid);
                Check(RequestsAfterRepaint(grid) == 12 && images.Count == cached + 6 && avatars.Count == cachedAvatars + 6,
                    "thumbnails and avatars recover on a later repaint after " + label);
            }

            server.Status = 404;
            var missing = Videos(6);
            foreach (var video in missing) video.ChannelAvatarUrl = "https://avatar.invalid/missing/" + video.Id;
            grid.SetVideos(missing);
            Check(RequestsAfterRepaint(grid) == 12, "missing images are requested once");
            PassRetryDelay(grid);
            Check(RequestsAfterRepaint(grid) == 0, "HTTP 404 stays final until the list is loaded again");
        }
    }

    static void ColumnsFollowScaling() {
        foreach (int logicalWidth in new[] { 1100, 1450, 1700, 2300 }) {
            int expected = 0;
            foreach (float scale in new[] { 1f, 1.25f, 1.5f, 1.75f, 2f }) {
                using (var font = new Font("Segoe UI", 9f * scale))
                using (var grid = new VideoGrid { Font = font }) {
                    // The scroll bar and the 12 px margin are not scaled here.
                    int fixedWidth = SystemInformation.VerticalScrollBarWidth + 12;
                    grid.Size = new Size((int)(logicalWidth * scale) + fixedWidth, (int)(700 * scale));
                    grid.SetVideos(Videos(25));
                    int columns = Field<int>(grid, "columns");
                    if (expected == 0) {
                        expected = columns;
                        Check(columns == logicalWidth / 260, logicalWidth + " px keeps " + columns + " columns at 100%");
                    } else Check(columns == expected, logicalWidth + " logical px keeps " + expected + " columns at " + (int)(scale * 100) + "% (" + columns + ")");
                }
            }
        }
        using (var font = new Font("Segoe UI", 18f))
        using (var grid = new VideoGrid { Font = font, Size = new Size(650, 500) }) {
            grid.SetVideos(Videos(25));
            Check(Field<int>(grid, "columns") == 2, "a narrow window at 200% keeps two columns");
        }
    }

    static void Raise(VideoGrid grid, string handler, EventArgs e) {
        typeof(VideoGrid).GetMethod(handler, Hidden).Invoke(grid, new object[] { e });
    }

    static void ScrollingUpdatesHover() {
        using (var font = new Font("Segoe UI", 9f))
        using (var grid = new VideoGrid { Size = new Size(1100, 700), Font = font }) {
            var handle = grid.Handle;
            grid.SetVideos(Videos(60));
            var button = grid.QuickActionBounds(1)[(int)VideoGrid.QuickAction.Download];
            var pointer = new Point(button.X + button.Width / 2, button.Y + button.Height / 2);
            Raise(grid, "OnMouseMove", new MouseEventArgs(MouseButtons.None, 0, pointer.X, pointer.Y, 0));
            Check(Field<int>(grid, "hoverCard") == 1 && Field<int>(grid, "hoverAction") == (int)VideoGrid.QuickAction.Download, "pointer hovers Download on card 1");

            bool matched = true, reachedButton = false;
            for (int notch = 0; notch < 40; notch++) {
                Raise(grid, "OnMouseWheel", new MouseEventArgs(MouseButtons.None, 0, pointer.X, pointer.Y, -120));
                int card, action = grid.HitTestQuickAction(pointer, out card);
                matched &= Field<int>(grid, "hoverCard") == card && Field<int>(grid, "hoverAction") == action;
                reachedButton |= card > 1 && action >= 0;
            }
            Check(grid.AutoScrollPosition.Y < 0 && matched, "after every wheel notch the hovered card and button are the ones under the pointer");
            Check(reachedButton, "the wheel check covered another card's quick action");

            Raise(grid, "OnMouseWheel", new MouseEventArgs(MouseButtons.None, 0, -50, 20, 120));
            Check(Field<int>(grid, "hoverCard") == -1, "scrolling with the pointer outside the grid clears the hover");

            grid.AutoScrollPosition = Point.Empty;
            Raise(grid, "OnMouseMove", new MouseEventArgs(MouseButtons.None, 0, pointer.X, pointer.Y, 0));
            Raise(grid, "OnKeyDown", new KeyEventArgs(Keys.Down));
            Check(grid.AutoScrollPosition.Y == 0 && Field<int>(grid, "hoverCard") == 1, "selecting a visible card with the keyboard keeps the hover");
            for (int i = 0; i < 6; i++) Raise(grid, "OnKeyDown", new KeyEventArgs(Keys.Down));
            Check(grid.AutoScrollPosition.Y < 0 && Field<int>(grid, "hoverCard") == -1, "keyboard scrolling clears the hover");
        }
    }

    [STAThread]
    static void Main(string[] args) {
        // The grid's downloads and ImageServer share the pool; reserve threads as the app does.
        typeof(Program).GetMethod("ReserveWorkerThreads", BindingFlags.Static | BindingFlags.NonPublic).Invoke(null, null);
        // Otherwise the first DoEvents drops the context and the grid's continuations run on pool threads.
        WindowsFormsSynchronizationContext.AutoInstall = false;
        SynchronizationContext.SetSynchronizationContext(new WindowsFormsSynchronizationContext());
        L.Set("en");
        using (server = new ImageServer()) {
            WebRequest.RegisterPrefix("https://i.ytimg.com/", server);
            WebRequest.RegisterPrefix("https://avatar.invalid/", server);
            var cases = new Dictionary<string, Action> {
                { "cache", ThumbnailCacheFitsViewport },
                { "retry", FailedThumbnailsRetry },
                { "columns", ColumnsFollowScaling },
                { "hover", ScrollingUpdatesHover }
            };
            foreach (var item in cases) if (args.Length == 0 || args.Contains(item.Key)) item.Value();
        }
    }
}
