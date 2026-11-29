import { useLayoutEffect, useRef } from 'react';
import { createPortal } from 'react-dom';
import styles from './AppLayouts.module.css';
import { trapDialogFocus } from '../common/dialogFocus';
import { usePreventScroll } from 'react-aria/usePreventScroll';

export default function NavigationDrawer({ label, left = false, onClose, children }) {
  const dialog = useRef(null);
  const backdropPress = useRef(false);
  usePreventScroll();

  useLayoutEffect(() => {
    const element = dialog.current;
    const trigger = document.activeElement;
    element.showModal();
    return () => {
      element.close();
      if (trigger?.isConnected) trigger.focus({ preventScroll: true });
    };
  }, []);

  return createPortal(
    <dialog
      ref={dialog}
      tabIndex={-1}
      onKeyDown={trapDialogFocus}
      aria-label={label}
      className={`${styles.drawerBackdrop} ${left ? styles.drawerBackdropLeft : ''}`}
      onCancel={(event) => {
        event.preventDefault();
        onClose();
      }}
      onClick={(event) => {
        if (backdropPress.current && event.target === event.currentTarget) onClose();
        backdropPress.current = false;
      }}
      onPointerDown={(event) => { backdropPress.current = event.target === event.currentTarget; }}
    >
      <div className={`${styles.drawerPanel} ${left ? styles.drawerPanelDark : ''}`}>
        {children}
      </div>
    </dialog>,
    document.body
  );
}
