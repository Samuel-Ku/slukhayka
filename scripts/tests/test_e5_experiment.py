"""Offline E5 experiment tests with synthetic token states and no model weights."""
import contextlib
import io
import json
import os
from pathlib import Path
import sys
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch

from scripts.recommend import build_e5_experiment as e5

try:
    import numpy as np
except ImportError:
    np = None


class ExperimentTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)

    def test_refuses_missing_or_wrong_revision_before_inference(self):
        with self.assertRaises(FileNotFoundError):
            e5.E5Encoder(self.root)
        (self.root / "model.onnx").write_bytes(b"other model")
        with self.assertRaisesRegex(ValueError, "model.onnx does not match"):
            e5.E5Encoder(self.root)

    @unittest.skipIf(np is None, "requires NumPy")
    def test_cpu_query_prefix_and_masked_mean(self):
        rt, tokenizers = Mock(), Mock()
        with patch.dict(sys.modules, onnxruntime=rt, tokenizers=tokenizers), patch.object(e5, "FILES", {}):
            encoder = e5.E5Encoder(self.root)
        self.assertEqual(3, rt.SessionOptions.return_value.intra_op_num_threads)
        self.assertEqual(["CPUExecutionProvider"], rt.InferenceSession.call_args.kwargs["providers"])
        tokenizer = encoder.tokenizer
        tokenizer.enable_truncation.assert_called_once_with(max_length=128)
        tokenizer.enable_padding.assert_called_once_with(pad_id=1, pad_token="<pad>")
        tokenizer.encode_batch.return_value = [
            SimpleNamespace(ids=[10, 1], attention_mask=[1, 0]),
            SimpleNamespace(ids=[20, 21], attention_mask=[1, 1]),
        ]
        encoder.session.get_inputs.return_value = [
            SimpleNamespace(name="input_ids"), SimpleNamespace(name="attention_mask")
        ]
        encoder.session.run.return_value = [np.array([[[2, 1], [70, 90]], [[1, 3], [3, 5]]])]
        vectors = encoder.encode(["Ліс", "Рідна мова"])
        tokenizer.encode_batch.assert_called_once_with(["query: Ліс", "query: Рідна мова"])
        np.testing.assert_array_equal(vectors, [[2, 1], [2, 4]])

    @unittest.skipIf(np is None, "requires NumPy")
    def test_unsigned_graph_identity_and_warm_cache(self):
        catalog = self.root / "catalog.json"
        catalog.write_text(json.dumps({"works": [{"workKey": name, "text": name} for name in "abc"]}))
        output = self.root / "graph.json"
        args = ["--model-dir", str(self.root), "--catalog", str(catalog), "--top-k", "1",
                "--cache", str(self.root / "cache.sqlite"), "--output", str(output)]
        with patch.dict(os.environ), patch.object(e5, "E5Encoder") as factory, contextlib.redirect_stdout(io.StringIO()):
            factory.return_value.encode.return_value = [[2, 0], [1, 1], [0, 3]]
            e5.main(args)
            e5.main(args)
            factory.assert_called_once_with(self.root)
        graph = json.loads(output.read_bytes())
        self.assertEqual("intfloat/multilingual-e5-small", graph["model"])
        self.assertEqual("614241f622f53c4eeff9890bdc4f31cfecc418b3", graph["revision"])
        self.assertNotIn("signature", graph)
        self.assertEqual([[1, 0.707107]], graph["neighbors"][0])
