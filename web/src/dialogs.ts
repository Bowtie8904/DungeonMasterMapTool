import { button, el, openDialog } from './core/dom';

function messageDialog(message: string | HTMLElement, title: string, acceptLabel: string, cancellable: boolean): Promise<boolean> {
  return new Promise(resolve => {
    let accepted = false;
    const accept = button(acceptLabel, () => { accepted = true; dialog.close(); }, { class: 'primary' });
    const cancel = button('Cancel', () => dialog.close());
    const dialog = openDialog({ class: 'app-message-dialog', ariaLabel: title, title,
      body: [typeof message === 'string' ? el('p', {}, message) : message], actions: [...(cancellable ? [cancel] : []), accept],
      restoreFocus: true, onClose: () => resolve(accepted) });
    (cancellable ? cancel : accept).focus();
  });
}

export function confirmDialog(message: string, title = 'Confirm action', acceptLabel = 'Continue'): Promise<boolean> {
  return messageDialog(message, title, acceptLabel, true);
}

export function noticeDialog(message: string | HTMLElement, title = 'Notice'): Promise<boolean> {
  return messageDialog(message, title, 'OK', false);
}
