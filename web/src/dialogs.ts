import { button, CANCEL_LABEL, el, openDialog } from './core/dom';

/** How a confirmation looks beyond its message, title and accept label. */
export interface ConfirmOptions {
  /** A destructive action: the accept button is drawn in the danger style. Cancel has the focus either way. */
  danger?: boolean;
  /** The label of the button that keeps things as they are ("Keep editing"); default Cancel. */
  cancelLabel?: string;
  /** The document the dialog opens in (a popout window's); default the main document. */
  owner?: Document;
}

function messageDialog(message: string | HTMLElement, title: string, acceptLabel: string, cancelLabel: string | undefined,
  options: Omit<ConfirmOptions, 'cancelLabel'> = {}): Promise<boolean> {
  return new Promise(resolve => {
    let accepted = false;
    const accept = button(acceptLabel, () => { accepted = true; dialog.close(); }, { class: options.danger ? 'danger' : 'primary' });
    const cancel = cancelLabel === undefined ? undefined : button(cancelLabel, () => dialog.close());
    const dialog = openDialog({ class: 'app-message-dialog', ariaLabel: title, title, ...options.owner && { owner: options.owner },
      body: [typeof message === 'string' ? el('p', {}, message) : message], actions: [...cancel ? [cancel] : [], accept], primary: accept,
      ...cancel && { cancel }, restoreFocus: true, onClose: () => resolve(accepted) });
    (cancel ?? accept).focus();
  });
}

/**
 * The app's one yes/no question: resolves true when the accept button was clicked, false on Cancel, Escape or close. Cancel
 * has the focus, so Enter on a freshly opened confirmation never runs the action.
 */
export function confirmDialog(message: string, title = 'Confirm action', acceptLabel = 'Continue', options: ConfirmOptions = {}): Promise<boolean> {
  return messageDialog(message, title, acceptLabel, options.cancelLabel ?? CANCEL_LABEL, options);
}

export function noticeDialog(message: string | HTMLElement, title = 'Notice'): Promise<boolean> {
  return messageDialog(message, title, 'OK', undefined);
}
