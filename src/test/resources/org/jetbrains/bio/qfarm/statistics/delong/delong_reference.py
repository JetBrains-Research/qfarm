"""Python reference for the DeLong test of QFARM.

DeLongReferenceComparisonTest compares the Kotlin DeLong implementation with this script. The test stores
the values that this script produced on the test's seeded input, so the test itself runs no Python.

Requirements: numpy and MLstatkit==0.1.91. The stored values were produced with numpy 2.2.6.

Input, on stdin: JSON {"labels": [0 or 1, ...], "scores1": [...], "scores2": [...]}.
Output, on stdout: JSON {"auc1", "auc2", "z", "p2", "p1"}. p2 is the two-sided p-value, p1 the one-sided
p-value for "scores2 has a higher AUC than scores1". In QFARM, scores1 is the parent and scores2 the child.

To check the stored values against this script, run from the project root:

    python3 -m venv .venv
    .venv/bin/pip install numpy MLstatkit==0.1.91
    DELONG_REFERENCE_PYTHON=.venv/bin/python ./gradlew test --tests '*DeLongReferenceComparisonTest'

If the script gives different values, update the stored values in the test.
"""
import sys
import json
import numpy as np
from MLstatkit import Delong_test

data = json.loads(sys.stdin.read())

y = np.array(data["labels"])
scores1 = np.array(data["scores1"])
scores2 = np.array(data["scores2"])

z, p_two, _, _, auc1, auc2, _ = Delong_test(
    y,
    scores1,
    scores2,
    alpha=0.95,
    return_ci=True,
    return_auc=True,
    verbose=0,
)

# Handle NaN safely
if np.isnan(z) or np.isnan(p_two):
    p_one = float("nan")
else:
    # Proper mathematical one-sided conversion
    if z > 0:
        p_one = p_two / 2.0
    else:
        p_one = 1.0 - (p_two / 2.0)

result = {
    "auc1": float(auc1),
    "auc2": float(auc2),
    "z": float(z),
    "p2": float(p_two),
    "p1": float(p_one)
}

print(json.dumps(result))
