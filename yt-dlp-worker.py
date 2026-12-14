import json
import sys
from urllib.parse import urlsplit

from yt_dlp import YoutubeDL, parse_options

MAX_OUTPUT = 32 * 1024 * 1024
sessions = {}
messages = []


class Quiet:
    def debug(self, message):
        if "signature solving failed" in message.lower():
            self.warning(message)

    def warning(self, message):
        if len(messages) < 16:
            messages.append(message[:1000])

    error = warning


def reply(request_id, code, output="", error=""):
    print(json.dumps({"id": request_id, "code": code, "output": output, "error": error},
                     ensure_ascii=True, separators=(",", ":")), flush=True)


def validate_guest_options(options):
    if not isinstance(options, list):
        raise ValueError("Expected extractor argument list.")
    if any(isinstance(arg, str) and arg.startswith("--cookies") for arg in options):
        raise ValueError("Cookies are unavailable in the guest worker.")


def extractor(options):
    validate_guest_options(options)
    key = tuple(arg for arg in options if arg != "--verbose")
    mode = "--js-runtimes" in key
    session = sessions.get(mode)
    if session is None or session[0] != key:
        if session is not None:
            sessions.pop(mode)
            session[1].close()
        params = parse_options([*key, "--verbose"]).ydl_opts
        params.update(logger=Quiet(), forcejson=False, dump_single_json=False, quiet=True)
        session = (key, YoutubeDL(params))
        sessions[mode] = session
    return session[1]


def extract(args):
    if not isinstance(args, list) or len(args) < 2 or args[-2] != "--":
        raise ValueError("Invalid guest extraction request.")
    url = args[-1]
    parsed = urlsplit(url)
    host = parsed.hostname or ""
    if (parsed.scheme != "https" or parsed.username is not None or parsed.port not in (None, 443)
            or not (host in ("youtube.com", "youtu.be") or host.endswith(".youtube.com"))):
        raise ValueError("Expected a YouTube video URL.")
    ydl = extractor(args[:-2])
    data = ydl.sanitize_info(ydl.extract_info(url, download=False))
    if data is None:
        raise ValueError("yt-dlp returned no metadata.")
    output = json.dumps(data, ensure_ascii=False, separators=(",", ":"))
    if len(output.encode("utf-8")) > MAX_OUTPUT:
        raise ValueError("Extractor response exceeds 32 MB.")
    return output


def main():
    sys.stdin.reconfigure(encoding="utf-8")
    sys.stdout.reconfigure(encoding="utf-8")
    try:
        line = sys.stdin.readline()
        if not line:
            return
        options = json.loads(line)
        extractor(options["fast"])
        validate_guest_options(options["node"])
        print("ready 1", flush=True)
        for line in sys.stdin:
            request = json.loads(line)
            messages.clear()
            try:
                output = extract(request["args"])
                reply(request["id"], 0, output, "\n".join(messages))
            except Exception as error:
                reply(request["id"], 1, error="\n".join([*messages, str(error)[:2000]]))
    finally:
        for _, ydl in sessions.values():
            ydl.close()


if __name__ == "__main__":
    main()
