import io
import re
import sys

def main():
    if len(sys.argv) < 2:
        sys.exit(2)
    path = sys.argv[1]
    needle = sys.stdin.read()
    text = io.open(path, encoding="utf-8").read()
    merged = re.sub(r'",\s*"', '', text)
    sys.exit(0 if needle in merged else 1)

if __name__ == "__main__":
    main()
