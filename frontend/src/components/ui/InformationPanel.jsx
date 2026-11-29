import styles from '../common/CommonUI.module.css';

/** Persistent guidance; important policy must remain visible rather than hidden in a tooltip. */
export function InformationPanel({ children, id, label, className = '' }) {
  return <div id={id} aria-label={label} className={`${styles.informationPanel} ${className}`}>
    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.7" aria-hidden="true">
      <circle cx="12" cy="12" r="9" /><path d="M12 11v6M12 7v1" />
    </svg>
    <div>{children}</div>
  </div>;
}
