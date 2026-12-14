"""
The speech and writing models aren't safe to use from two threads at once. The PC's own dictation, Live
Transcription and a dictation from the phone all go through the same two objects, so they take turns.
"""

import functools
import threading


def one_at_a_time(method):
    @functools.wraps(method)
    def wrapper(self, *args, **kwargs):
        # setdefault: also works for stand-ins built without __init__; re-entrant for methods that call each other
        with self.__dict__.setdefault("_model_lock", threading.RLock()):
            return method(self, *args, **kwargs)

    return wrapper
