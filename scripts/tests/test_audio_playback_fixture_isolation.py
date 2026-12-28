"""Static isolation contract; real playback still needs the device suite."""
from pathlib import Path
import re
import unittest


SOURCE = (Path(__file__).resolve().parents[2] / 'app/src/androidTest/java/'
          'com/slukhayka/audiobooks/audio/AudioPlaybackEspressoTest.kt')


class AudioPlaybackFixtureIsolationTest(unittest.TestCase):
    def setUp(self):
        self.source = SOURCE.read_text()

    def test_graph_keys_are_method_owned_including_process_wide_memo_key(self):
        self.assertIn('private val fixtureId = UUID.randomUUID().toString()', self.source)
        for name in ('fixtureBookId', 'fixtureChapterId', 'siblingId',
                     'siblingChapterId', 'siblingTrackId', 'fixtureWorkKey', 'fixtureBookTitle'):
            with self.subTest(key=name):
                declaration = re.search(rf'private val {name}(?:: String)? = "([^"\n]+)"', self.source)
                self.assertIsNotNone(declaration)
                self.assertIn('$fixtureId', declaration.group(1))
        self.assertIn('EditionId.forBook("", fixtureBookId)', self.source)
        self.assertIn('EditionId.forBook("", siblingId)', self.source)
        self.assertIn('val workKey = fixtureWorkKey', self.source)
        self.assertIn('File(app.filesDir, "fixture_short-$fixtureId.mp3")', self.source)
        self.assertNotRegex(self.source, r'(?m)^        val (?:siblingId|workKey) = "')

    def test_real_engine_queue_and_own_resume_anchors_are_cleared(self):
        teardown = self.source.split('fun removeFixtureAudio() {', 1)[1].split('@Before', 1)[0]
        setup = self.source.split('fun seedDeterministicLibrary() {', 1)[1].split('@Test', 1)[0]
        for phase in (setup, teardown):
            self.assertRegex(phase, r'manager\.stopAndClear\(\)\s*(?://[^\n]*\n\s*)?manager\.player\.clearMediaItems\(\)')
            self.assertIn('runOnMainSync', phase)
        self.assertIn('database.withTransaction', teardown)
        self.assertIn('for (bookId in listOf(fixtureBookId, siblingId))', teardown)
        for delete in ('deletePlaybackProgressForBook', 'deleteBookmarksForBook',
                       'deletePlaybackEventsForBook', 'deleteTracksForBook',
                       'deleteSourcesForBook', 'deleteChaptersForBook',
                       'deleteEditionsForWork', 'deleteLibraryEntry', 'deleteAudiobook'):
            self.assertIn(f'dao.{delete}(bookId)', teardown)
        self.assertIn('dao.deleteWork(fixtureWorkKey)', teardown)
        self.assertIn('finally {', teardown)
        self.assertIn('failingAudio?.stop()', teardown)
        self.assertIn('fixtureAudio.delete()', teardown)


if __name__ == '__main__':
    unittest.main()
