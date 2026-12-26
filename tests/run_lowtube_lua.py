"""Run tests/test_lowtube_lua.lua through lupa where the bundled mpv is missing.
The Lua file installs its own mp mocks and ends with os.exit, so it needs its own process.
Requires Python + lupa. No network, media or user files are accessed.
"""
import os
from pathlib import Path
import sys
from lupa import LuaRuntime

os.chdir(Path(__file__).resolve().parents[1])
LuaRuntime().execute("dofile('tests/test_lowtube_lua.lua')")
sys.exit('test_lowtube_lua.lua returned without reporting a result')
