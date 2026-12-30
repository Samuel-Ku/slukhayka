"""Run unittest discovery once and distribute whole modules on Linux CI."""
import argparse
from concurrent.futures import ProcessPoolExecutor
import io
import multiprocessing
import sys
import unittest


def run_module(index):
    log = io.StringIO()
    result = unittest.TextTestRunner(stream=log, verbosity=0).run(modules[index])
    return result.testsRun, result.wasSuccessful(), log.getvalue()


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("command", choices=["discover"])
    parser.add_argument("-s", required=True)
    parser.add_argument("-p", required=True)
    args = parser.parse_args()
    # Fork after discovery so even import failures and load_tests suites
    # reach a worker without pickling test cases. Keep module fixtures intact.
    global modules
    modules = list(unittest.defaultTestLoader.discover(args.s, args.p))
    modules.sort(key=lambda suite: suite.countTestCases(), reverse=True)
    total = 0
    passed = True
    with ProcessPoolExecutor(max_workers=4, mp_context=multiprocessing.get_context("fork")) as pool:
        for count, ok, output in pool.map(run_module, range(len(modules))):
            total += count
            if not ok:
                passed = False
                print(output, file=sys.stderr)
    print(f"Ran {total} tests in {len(modules)} suites")
    return 0 if passed and total else 1


if __name__ == "__main__":
    sys.exit(main())
