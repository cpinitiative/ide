import { Checker } from 'pyright-internal/analyzer/checker';
import { AnalyzerService } from 'pyright-internal/analyzer/service';
import { OperationCanceledException } from 'pyright-internal/common/cancellationUtils';
import type { CancellationToken } from 'vscode-languageserver';

/** Upstream already waits for 250 ms without edits before it starts an analysis. */
const EXTRA_QUIET_MS = 150;
const FIRST_SLICE_MS = 50;
const SLICE_GROWTH = 1.2;

let sliceEnd = Infinity;
let interrupted = false;

// The checker visits one syntax node after the other and evaluates types as it goes. Interrupting
// it between nodes leaves the evaluator consistent. Upstream's own cancellation token is looked at
// in the middle of evaluations, where stopping can leave half-built types in the cache; upstream
// gets away with that because it cancels when the program changed and the cache is void anyway.
const walk = Checker.prototype.walk;
Checker.prototype.walk = function (node) {
	if (performance.now() > sliceEnd) {
		interrupted = true;
		throw new OperationCanceledException();
	}
	walk.call(this, node);
};

/**
 * Checks files in slices, so that requests do not have to wait for a long check to finish.
 *
 * The checker cannot be suspended, only cancelled. That is good enough, because the types it has
 * worked out so far stay cached: starting over quickly gets back to where the last slice stopped,
 * for about 5% more work in total. Slices grow so that this is certain to end even where getting back
 * takes longer than the first slice.
 */
export class SlicedAnalyzerService extends AnalyzerService {
	/** Calls back once all messages received so far have been handled. */
	whenIdle!: (callback: () => void) => void;

	protected override runAnalysis(token: CancellationToken) {
		// The token is cancelled by the next edit.
		setTimeout(() => this._runSlice(token, FIRST_SLICE_MS), EXTRA_QUIET_MS);
	}

	private _runSlice(token: CancellationToken, milliseconds: number) {
		if (token.isCancellationRequested) return;
		sliceEnd = performance.now() + milliseconds;
		interrupted = false;
		super.runAnalysis(token);
		sliceEnd = Infinity;
		if (interrupted) this.whenIdle(() => this._runSlice(token, milliseconds * SLICE_GROWTH));
	}
}
