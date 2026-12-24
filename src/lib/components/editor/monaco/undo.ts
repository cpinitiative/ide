import * as monaco from 'monaco-editor';
import type { MonacoBinding } from 'y-monaco';
import * as Y from 'yjs';

/** What Monaco's type definitions leave out. */
type Editor = monaco.editor.IStandaloneCodeEditor & {
	contextKeyService: { getContextKeyValue: (key: string) => unknown };
};
type Model = monaco.editor.ITextModel & {
	undo?: () => void;
	redo?: () => void;
	canUndo?: () => boolean;
	canRedo?: () => boolean;
	_undoRedoService: { getLastElement: (uri: monaco.Uri) => unknown };
	_applyUndoRedoEdits: (
		edits: monaco.editor.IIdentifiedSingleEditOperation[],
		eol: monaco.editor.EndOfLineSequence,
		isUndoing: boolean,
		isRedoing: boolean,
		alternativeVersionId: number,
		selections: monaco.Selection[] | null
	) => void;
};

/** The editor before or after a step. */
type State = {
	/** Of the text. An undo brings the old one back. */
	version: number;
	eol: monaco.editor.EndOfLineSequence;
	selections: { anchor: Y.RelativePosition; head: Y.RelativePosition }[];
};

/**
 * Makes undo and redo take back the user's own edits only.
 *
 * Monaco remembers edits by their position. It doesn't know when a collaborator's edit moves the
 * text, so its own undo would then damage the text. Yjs knows, so this lets Yjs undo. Monaco still
 * decides what one step is, except in vim mode.
 */
export const useYjsUndo = (
	editor: monaco.editor.IStandaloneCodeEditor,
	text: Y.Text,
	binding: MonacoBinding
) => {
	const { EditorOption, TextEditorCursorStyle } = monaco.editor;
	const { DownArrow, LeftArrow, RightArrow, UpArrow } = monaco.KeyCode;
	const doc = text.doc!;
	const model = editor.getModel() as Model;
	const undoManager = new Y.UndoManager(text, {
		trackedOrigins: new Set([binding]),
		captureTimeout: Infinity // until stopCapturing()
	});

	const isVim = () => !!(editor as Editor).contextKeyService.getContextKeyValue('vim.active');
	const isVimNormalMode = () =>
		isVim() && editor.getOption(EditorOption.cursorStyle) === TextEditorCursorStyle.Block;

	const toRelative = (position: monaco.IPosition) =>
		// Stay on this line when a collaborator inserts one above or below.
		Y.createRelativePositionFromTypeIndex(
			text,
			model.getOffsetAt(position),
			position.column === 1 ? 0 : -1
		);
	const getState = (): State => ({
		version: model.getAlternativeVersionId(),
		eol: model.getEndOfLineSequence(),
		selections: editor.getSelections()!.map((selection) => {
			const head = toRelative(selection.getPosition());
			return {
				anchor: selection.isEmpty() ? head : toRelative(selection.getSelectionStart()),
				head
			};
		})
	});

	// Every step remembers the state before and after it.
	let state = getState();
	let editedStep: Map<string, State> | undefined;
	const updateState = () => {
		// If the edit comes from the small editor of "Go to References", Yjs doesn't have it yet.
		if (model.getValueLength() === text.length) state = getState();
	};
	undoManager.on('stack-item-added', ({ stackItem, origin }) => {
		if (origin === undoManager) stackItem.meta = undoManager.currStackItem!.meta;
		else stackItem.meta.set('before', state).set('after', state);
	});

	let monacoStep: unknown;
	const beforeTransaction = ({ origin }: Y.Transaction) => {
		if (origin !== binding || isVim()) return;
		const step = model._undoRedoService.getLastElement(model.uri);
		if (step !== monacoStep) undoManager.stopCapturing();
		monacoStep = step;
	};
	const afterTransaction = ({ origin }: Y.Transaction) => {
		if (origin === binding) editedStep = undoManager.undoStack.at(-1)?.meta;
	};
	doc.on('beforeTransaction', beforeTransaction);
	doc.on('afterTransaction', afterTransaction);

	// In vim mode, a new step begins with a key in normal mode, when the user goes back to normal mode
	// (vim also does that itself, while it repeats a command), or when an arrow key moves the cursor.
	let isInserting = false;
	let isArrowKey = false;
	const onInput = () => {
		isInserting = !isVimNormalMode();
		if (!isInserting) undoManager.stopCapturing();
	};
	const listeners = [
		editor.onDidChangeConfiguration(() => isInserting && onInput()),
		editor.onMouseDown(onInput),
		editor.onKeyDown(({ keyCode }) => {
			isArrowKey = [DownArrow, LeftArrow, RightArrow, UpArrow].includes(keyCode);
			onInput();
		}),
		// The cursors have moved too when this comes.
		editor.onDidChangeModelContent(() => {
			updateState();
			editedStep?.set('after', state);
			editedStep = undefined;
		}),
		editor.onDidChangeCursorSelection(({ modelVersionId, oldModelVersionId }) => {
			// After an edit, the event above has done it. With many cursors it takes long.
			if (modelVersionId === oldModelVersionId) updateState();
			if (isVim() && isArrowKey) undoManager.stopCapturing();
		})
	];

	// Yjs restores deleted text as a copy. The steps that inserted the text have to know the copy, or
	// they take back a wrong part of it when the user has edited it.
	const followCopies = () =>
		doc.transact((transaction) => {
			for (const step of [...undoManager.undoStack, ...undoManager.redoStack]) {
				const insertions = Y.createDeleteSet();
				Y.iterateDeletedStructs(transaction, step.insertions, (struct) => {
					const { client, clock } = (struct as Y.Item).redone ?? struct.id;
					if (!insertions.clients.has(client)) insertions.clients.set(client, []);
					insertions.clients.get(client)!.push({ clock, len: struct.length });
				});
				step.insertions = Y.mergeDeleteSets([insertions]);
			}
		});

	/** Turns a change of the text into edits. The model still has the old text. */
	const toEdits = (delta: Y.YTextEvent['delta']) => {
		let offset = 0;
		return delta.flatMap(({ retain = 0, delete: deleted = 0, insert = '' }) => {
			const [start, end] = [offset, offset + deleted].map((o) => model.getPositionAt(o));
			offset += retain + deleted;
			return retain
				? []
				: { range: monaco.Range.fromPositions(start, end), text: insert as string };
		});
	};

	/** Where selections are in the text that Yjs has now. */
	const toSelections = (selections: State['selections']) => {
		const lineStarts = [0];
		for (const { index } of text.toString().matchAll(/\n/g)) lineStarts.push(index + 1);
		const toPosition = (relative: Y.RelativePosition) => {
			const offset = Y.createAbsolutePositionFromRelativePosition(relative, doc)!.index;
			const line = lineStarts.findLastIndex((start) => start <= offset);
			return new monaco.Position(line + 1, offset - lineStarts[line] + 1);
		};
		return selections.map(({ anchor, head }) =>
			monaco.Selection.fromPositions(toPosition(anchor), toPosition(head))
		);
	};

	const takeStep = (direction: 'undo' | 'redo', isNormalMode = isVimNormalMode()) => {
		const isUndo = direction === 'undo';
		const beforeRedo: State = undoManager.redoStack.at(-1)?.meta.get('before') ?? state;
		const [startOfRedo] = toSelections([beforeRedo.selections[0]]);
		let edits: ReturnType<typeof toEdits> = [];
		const onTextChange = ({ delta }: Y.YTextEvent) => (edits = toEdits(delta));

		text.observe(onTextChange);
		// The binding has to look away. It would make one edit for each place, which takes seconds if
		// there are many cursors.
		binding.mux(() => {
			const step = undoManager[direction]();
			undoManager.stopCapturing();
			if (!step) return;
			followCopies();

			const [before, after]: State[] = ['before', 'after'].map((name) => step.meta.get(name));
			const [from, to] = isUndo ? [after, before] : [before, after];
			let selections = toSelections(to.selections);
			if (isNormalMode) {
				// Vim goes to where the change begins, also after redo.
				const [start] = isUndo ? selections : [startOfRedo];
				selections = [monaco.Selection.fromPositions(start.getStartPosition())];
			}
			model._applyUndoRedoEdits(
				edits,
				to.eol,
				isUndo,
				!isUndo,
				// A collaborator may have changed the text meanwhile.
				from.version === model.getAlternativeVersionId() ? to.version : model.getVersionId() + 1,
				editor.hasTextFocus() ? selections : null
			);
			// The binding has drawn the collaborators' cursors before the edit.
			binding._rerenderDecorations();
		});
		text.unobserve(onTextChange);
	};

	// Keys, commands and menus all end here.
	model.undo = () => takeStep('undo');
	model.redo = () => takeStep('redo');
	model.canUndo = () => undoManager.canUndo();
	model.canRedo = () => undoManager.canRedo();

	// Except for :u and :redo in vim's command line.
	const addVimCommand = (direction: 'undo' | 'redo', command: RegExp) =>
		editor.addAction({
			id: `vim-${direction}`,
			label: direction,
			keybindings: [monaco.KeyCode.Enter],
			precondition: `!editorReadonly && vim.mode == 'CommandlineInProgress' && vim.command =~ ${command}`,
			run: () => {
				takeStep(direction, true);
				editor.trigger('', 'extension.vim_escape', null);
			}
		});
	listeners.push(addVimCommand('undo', /^:u(ndo)?$/), addVimCommand('redo', /^:redo?$/));

	return () => {
		for (const name of ['undo', 'redo', 'canUndo', 'canRedo']) Reflect.deleteProperty(model, name);
		listeners.forEach((listener) => listener.dispose());
		doc.off('beforeTransaction', beforeTransaction);
		doc.off('afterTransaction', afterTransaction);
		undoManager.destroy();
	};
};
