// Password checklist (Figma "Style E/Password rule"): a square dot per rule, green once the rule is met.
import { getPasswordRules } from './PasswordRule.rules';
import styles from './PasswordRule.module.css';

export interface PasswordRuleProps {
  password: string;
  /** For aria-describedby, when the list is not the description of a field. */
  id?: string;
}

export function PasswordRule({ password, id }: PasswordRuleProps) {
  // No aria-label: in a field's description, Chrome would read the label instead of the rules.
  return (
    <ul id={id} className={styles.rules} role="list">
      {getPasswordRules(password).map(({ id: ruleId, label, met }) => (
        <li className={met ? `${styles.rule} ${styles.met}` : styles.rule} key={ruleId}>
          {label}<span className="ui-visually-hidden">{met ? ' (met)' : ' (not met)'}</span>
        </li>
      ))}
    </ul>
  );
}
