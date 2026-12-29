"""Тести scripts/whereami.sh — з ІЗОЛЯЦІЄЮ, яка не дає торкнутись справжнього репо.

ІСТОРІЯ, ЯКУ ЦЕЙ ФАЙЛ ЗОБОВ'ЯЗАНИЙ ПАМ'ЯТАТИ.

Перша версія цих тестів робила `git init`, `git checkout`, `git commit` і
`git push` у тимчасовій теці — і `push` пішов у СПРАВЖНІЙ `origin`, бо жоден із
викликів не був ізольований від дерева, у якому бігли тести. Три сміттєві
коміти лягли в `refs/heads/main` на GitHub; `main` довелось відновлювати
`--force-with-lease` на `4caded19`, знайшовши справжнє значення в reflog.

Тому тут три незалежні замки, і кожен — обов'язковий:

1. КОЖЕН виклик git іде з ЯВНИМИ `GIT_DIR` і `GIT_WORK_TREE`, що вказують у
   тимчасовий репозиторій. Немає жодного «просто git» успадкованого з оточення.
2. `setUp` ВІДМОВЛЯЄТЬСЯ працювати, якщо шлях не під `mkdtemp`: тест не має
   права торкнутись нічого, крім теки, яку сам створив.
3. **Жодного `push` тут немає взагалі.** Віддалений `origin` — ЛОКАЛЬНИЙ bare
   репозиторій у тій самій тимчасовій теці, і це перевіряється явно: якщо
   `origin` вказує на GitHub або на будь-що поза `mkdtemp`, тест падає.

Якщо хтось колись додасть сюди `push` — він піде в локальний bare, а не в
мережу, бо іншого `origin` тут не існує.
"""

import ast
import os
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

SCRIPT = Path(__file__).resolve().parents[1] / "whereami.sh"


class IsolationViolation(AssertionError):
    """Порушення ізоляції — це помилка тесту, а не невдача продукту."""


class Repo:
    """Тимчасовий git-репозиторій, який НЕ МОЖЕ бути справжнім.

    Кожен виклик git отримує явні `GIT_DIR`/`GIT_WORK_TREE`. `push` не
    викликається ніде. `origin` — локальний bare у цій же теці.
    """

    def __init__(self, root: Path):
        root = Path(root).resolve()
        # Замок 2: шлях мусить бути під mkdtemp — інакше відмова.
        if Path(tempfile.gettempdir()).resolve() not in root.parents:
            raise IsolationViolation(
                "ти не під mkdtemp — тест відмовляється працювати (%s)" % root
            )
        self.root = root
        self.work = root / "work"
        self.gitdir = root / "work" / ".git"
        self.bare = root / "origin.git"
        self.work.mkdir(parents=True)

        self._git("init", "-q", "--initial-branch=main", "--bare", str(self.bare),
                  cwd=str(root), work=None)
        self._git("init", "-q", "--initial-branch=main", str(self.work),
                  cwd=str(root), work=self.work)
        # Замок 3: origin — ЛОКАЛЬНИЙ шлях, і це перевіряється.
        self._git("remote", "add", "origin", str(self.bare))
        origin_url = self._git("remote", "get-url", "origin").stdout.strip()
        if Path(origin_url).resolve() != self.bare:
            raise IsolationViolation("origin не локальний: %s" % origin_url)

    def _env(self):
        env = {key: value for key, value in os.environ.items() if not key.startswith("GIT_")}
        # Замок 1: явні GIT_DIR і GIT_WORK_TREE. Жодного успадкованого.
        env["GIT_DIR"] = str(self.gitdir)
        env["GIT_WORK_TREE"] = str(self.work)
        env["GIT_CONFIG_GLOBAL"] = "/dev/null"
        env["GIT_CONFIG_SYSTEM"] = "/dev/null"
        return env

    def _git(self, *args, cwd=None, work="SENTINEL"):
        if work == "SENTINEL":
            work = self.work
        env = self._env()
        if work is None:
            env["GIT_DIR"] = str(self.bare)
            env.pop("GIT_WORK_TREE", None)
        return subprocess.run(
            ["git", *args], capture_output=True, text=True,
            cwd=str(cwd or self.work), env=env, check=True,
        )

    def commit(self, message, files=None):
        for name, body in (files or {"f.txt": "x"}).items():
            (self.work / name).write_text(body, encoding="utf-8")
        self._git("add", "-A")
        self._git("-c", "user.name=T", "-c", "user.email=t@example.invalid",
                  "commit", "-q", "-m", message)
        return self._git("rev-parse", "HEAD").stdout.strip()

    def whereami(self, *args, cwd=None):
        """Запускає whereami.sh з ізольованим оточенням git."""
        return subprocess.run(
            ["bash", str(SCRIPT), *args], capture_output=True, text=True,
            cwd=str(cwd or self.work), env=self._env(), check=False,
        )


class WhereamiTest(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp(prefix="whereami-test-"))
        self.repo = Repo(self.tmp)

    def tearDown(self):
        # Прибираємо ЛИШЕ те, що самі створили під mkdtemp.
        shutil.rmtree(self.tmp, ignore_errors=True)

    def test_a_matching_tree_reports_zero_difference(self):
        """Гілка збігається з origin/main за набором файлів → код 0."""
        self.repo.commit("перший")
        # main у bare ще порожній, тож кладемо туди той самий коміт БЕЗ push:
        # update-ref у ЛОКАЛЬНОМУ bare — це не мережева операція.
        head = self.repo._git("rev-parse", "HEAD").stdout.strip()
        # Локальний ref у ЦЬОМУ репо — жодної мережі, жодного push.
        self.repo._git("update-ref", "refs/remotes/origin/main", head)
        result = self.repo.whereami()
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn("файлів лише в main: 0", result.stdout)

    def test_a_file_missing_here_is_reported(self):
        """Файл є в origin/main і немає тут → код 1, число > 0."""
        head = self.repo.commit("перший")
        self.repo._git("rm", "-q", "--cached", "f.txt")
        (self.repo.work / "f.txt").unlink()
        (self.repo.work / "g.txt").write_text("y", encoding="utf-8")
        self.repo._git("add", "-A")
        self.repo._git("-c", "user.name=T", "-c", "user.email=t@example.invalid",
                       "commit", "-q", "-m", "другий")
        self.repo._git("update-ref", "refs/remotes/origin/main", head)
        result = self.repo.whereami()
        self.assertEqual(1, result.returncode, result.stdout)
        self.assertIn("файлів лише тут:    1", result.stdout)

    def test_the_both_sides_are_counted_separately(self):
        """Розбіжність: скільки комітів ПОЗАДУ і скільки ПОПЕРЕДУ — різні числа.

        Саме заради цих двох цифр скрипт і існує. Тест будує СПРАВЖНЮ
        розбіжність, бо на однобокій історії (лише попереду) обидві форми
        `..` і `...` дають однакове `0 N` — і мутація лишається зеленою,
        хоч ламає підрахунок. Перевірено прогоном: з `"$BASE..HEAD"`
        (дві крапки) числа міняються місцями, і цей тест червоніє.
        """
        root = self.repo.commit("перший")
        self.repo._git("checkout", "-q", "-b", "side", root)
        (self.repo.work / "side.txt").write_text("s", encoding="utf-8")
        self.repo._git("add", "-A")
        self.repo._git(
            "-c", "user.name=T", "-c", "user.email=t@example.invalid",
            "commit", "-q", "-m", "бік",
        )
        # origin/main — коміт з ІНШОЇ лінії, якого в HEAD немає.
        self.repo._git("checkout", "-q", "-b", "other", root)
        (self.repo.work / "other.txt").write_text("o", encoding="utf-8")
        self.repo._git("add", "-A")
        other = self.repo._git(
            "-c", "user.name=T", "-c", "user.email=t@example.invalid",
            "commit", "-q", "-m", "інший",
        )
        other_sha = self.repo._git("rev-parse", "HEAD").stdout.strip()
        self.repo._git("update-ref", "refs/remotes/origin/main", other_sha)
        self.repo._git("checkout", "-q", "side")
        self.repo.commit("ще один бічний коміт", {"side.txt": "ще"})
        result = self.repo.whereami()
        self.assertIn("позаду 1", result.stdout, result.stdout)
        self.assertIn("попереду 2", result.stdout, result.stdout)


    def test_the_branch_order_is_three_numbers_in_one_line(self):
        """Порядок гілок — три числа одним рядком, а не три команди.

        `git branch | wc -l`, `git worktree list | wc -l` і `git branch -r |
        wc -l` — це те, що досі коштувало трьох читань на кожне питання «а
        скільки їх». Тут піниться, що рядок є і що кожне число — справжнє.
        """
        head = self.repo.commit("перший")
        self.repo._git("update-ref", "refs/remotes/origin/main", head)
        self.repo._git("symbolic-ref", "refs/remotes/origin/HEAD", "refs/remotes/origin/main")
        result = self.repo.whereami()
        self.assertIn("гілок: 1 локальних, 1 дерев, 1 в origin", result.stdout,
                      result.stdout)

    def test_mine_names_which_named_paths_are_dirty(self):
        """`--mine` відповідає про НАЗВАНІ шляхи: свій бруд не стає чужим."""
        head = self.repo.commit("перший")
        self.repo._git("update-ref", "refs/remotes/origin/main", head)
        (self.repo.work / "f.txt").write_text("змінено", encoding="utf-8")
        (self.repo.work / "g.txt").write_text("новий", encoding="utf-8")
        result = self.repo.whereami("--mine", "f.txt", "g.txt", "h.txt")
        self.assertEqual(2, result.returncode, result.stdout)
        self.assertIn("брудний: f.txt", result.stdout)
        self.assertIn("немає:   h.txt", result.stdout)
        self.assertIn("мої незакомічені: 2 з 3", result.stdout)

    def test_mine_returns_zero_for_clean_and_one_for_dirty(self):
        self.repo.commit("перший")
        (self.repo.work / "other.txt").write_text("новий", encoding="utf-8")
        self.assertEqual(0, self.repo.whereami("--mine", "f.txt").returncode)
        self.assertEqual(1, self.repo.whereami("--mine", "f.txt", "other.txt").returncode)
        (self.repo.work / "f.txt").write_text("зміна", encoding="utf-8")
        self.assertEqual(1, self.repo.whereami("--mine", "f.txt").returncode)

    def test_mine_refuses_a_status_failure(self):
        self.repo.commit("перший")
        outside = self.repo.root / "outside.txt"
        outside.touch()
        result = self.repo.whereami("--mine", str(outside))
        self.assertEqual(2, result.returncode, result.stdout)
        self.assertNotIn("чистий:", result.stdout)

    def test_bare_repository_is_not_a_worktree(self):
        env = self.repo._env()
        env.pop("GIT_WORK_TREE")
        env["GIT_DIR"] = str(self.repo.bare)
        with patch.object(self.repo, "_env", return_value=env):
            result = self.repo.whereami("--mine", "HEAD", cwd=self.repo.bare)
        self.assertEqual(2, result.returncode, result.stdout)
        self.assertIn("не всередині", result.stderr)

    def test_unreadable_history_is_never_main(self):
        head = self.repo.commit("перший")
        self.repo._git("update-ref", "refs/remotes/origin/main", head)
        self.repo.commit("другий", {"f.txt": "друга версія"})
        (self.repo.gitdir / "objects" / head[:2] / head[2:]).unlink()
        for args in [(), ("--quiet",)]:
            with self.subTest(args=args):
                result = self.repo.whereami(*args)
                self.assertEqual(2, result.returncode, result.stdout)
                self.assertNotIn("на main", result.stdout)

    def test_missing_tree_is_not_an_empty_file_set(self):
        head = self.repo.commit("перший")
        self.repo._git("update-ref", "refs/remotes/origin/main", head)
        tree = self.repo._git("rev-parse", "HEAD^{tree}").stdout.strip()
        (self.repo.gitdir / "objects" / tree[:2] / tree[2:]).unlink()
        result = self.repo.whereami()
        self.assertEqual(2, result.returncode, result.stdout)
        self.assertNotIn("файлів лише", result.stdout)

    def test_missing_temp_directory_stops_before_file_listing(self):
        head = self.repo.commit("перший")
        self.repo._git("update-ref", "refs/remotes/origin/main", head)
        with patch.dict(os.environ, {"TMPDIR": str(self.tmp / "missing")}):
            result = self.repo.whereami()
        self.assertEqual(2, result.returncode, result.stdout)
        self.assertNotIn("файлів лише", result.stdout)

    def test_mine_without_paths_refuses(self):
        """`--mine` без шляхів — відмова (код 2), а не «все чисто»."""
        result = self.repo.whereami("--mine")
        self.assertEqual(2, result.returncode)
        self.assertIn("без шляхів", result.stderr)

    def test_a_missing_origin_main_is_an_error(self):
        """Немає origin/main → код 2, а не тихе «все гаразд»."""
        self.repo.commit("перший")
        self.repo._git("update-ref", "-d", "refs/remotes/origin/main")
        result = self.repo.whereami()
        self.assertEqual(2, result.returncode)
        self.assertIn("недоступне", result.stderr)

    def test_quiet_prints_one_line(self):
        """--quiet — рівно один рядок вердикту."""
        head = self.repo.commit("перший")
        self.repo._git("update-ref", "refs/remotes/origin/main", head)
        result = self.repo.whereami("--quiet")
        self.assertEqual(0, result.returncode)
        self.assertEqual(1, len(result.stdout.strip().splitlines()))

    def test_the_test_itself_refuses_a_non_temp_path(self):
        """Замок 2 перевіряється: Repo відмовляється поза mkdtemp."""
        with self.assertRaises(IsolationViolation):
            Repo(Path("/home/stealth/Projects/slukhayka"))

    def test_a_sibling_with_the_same_prefix_is_not_a_temp_child(self):
        with patch.object(tempfile, "gettempdir", return_value=str(self.tmp / "tmp")):
            with self.assertRaises(IsolationViolation):
                Repo(self.tmp / "tmp-old")

    def test_git_storage_overrides_do_not_escape_the_fixture(self):
        with patch.dict(os.environ, {"GIT_COMMON_DIR": "outside", "GIT_OBJECT_DIRECTORY": "outside"}):
            env = self.repo._env()
        self.assertNotIn("GIT_COMMON_DIR", env)
        self.assertNotIn("GIT_OBJECT_DIRECTORY", env)

    def test_failed_setup_command_stops_the_fixture(self):
        with self.assertRaises(subprocess.CalledProcessError):
            self.repo._git("rev-parse", "--verify", "refs/heads/nonexistent")

    def test_origin_is_never_the_real_github(self):
        """Замок 3 перевіряється: origin тимчасового репо — локальний."""
        url = self.repo._git("remote", "get-url", "origin").stdout.strip()
        self.assertNotIn("github.com", url)
        # Корінь репо РОЗВ'ЯЗАНИЙ (`Repo.__init__`): на macOS `/var` — симлінк
        # на `/private/var`, тож порівняння з невирішеним `mkdtemp` дало б хибне
        # «origin не локальний» (та сама межа, що в `local-environment.md`).
        self.assertEqual(self.repo.bare, Path(url).resolve())

    def test_no_push_call_exists_in_this_file(self):
        """Сторож проти повернення інциденту: у тесті НЕМАЄ ВИКЛИКУ push.

        Перевіряється саме ВИКЛИК, а не слово: `push` згадується в докстрінгу —
        і мусить згадуватись, бо докстрінг пояснює інцидент. Наївний пошук
        підрядка ловив би пояснення замість небезпеки, тому тут AST.
        """
        offenders = self._push_calls(Path(__file__).read_text(encoding="utf-8"))
        self.assertEqual([], offenders, "у тесті є виклик git push — це інцидент")

    def test_push_guard_recognizes_literal_argument_vectors(self):
        for command in [
            'subprocess.run(["git", "push"])',
            'subprocess.run(("git", "push"))',
            'subprocess.run(args=["git", "push"])',
            'repo._git("push")',
        ]:
            with self.subTest(command=command):
                self.assertEqual([1], self._push_calls(command))

    @staticmethod
    def _push_calls(source):
        tree = ast.parse(source)
        offenders = []
        for node in ast.walk(tree):
            if isinstance(node, ast.Call):
                for arg in [*node.args, *(kw.value for kw in node.keywords if kw.arg == "args")]:
                    parts = arg.elts if isinstance(arg, (ast.List, ast.Tuple)) else [arg]
                    if any(isinstance(part, ast.Constant) and part.value == "push" for part in parts):
                        offenders.append(node.lineno)
        return offenders


if __name__ == "__main__":
    unittest.main()
