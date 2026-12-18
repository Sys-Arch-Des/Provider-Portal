import { getPasswordRules } from './PasswordRule.rules';
import styles from './PasswordRule.module.css';

export interface PasswordRuleProps {
  password: string;
}

export function PasswordRule({ password }: PasswordRuleProps) {
  return (
    <ul className={styles.rules} role="list" aria-label="Password requirements">
      {getPasswordRules(password).map(({ id, label, met }) => (
        <li className={styles.rule} key={id}>
          <span className={met ? styles.met : undefined} aria-hidden="true">{met ? '✓' : '○'}</span>
          <span>{label}<span className="ui-visually-hidden">{met ? ' (met)' : ' (not met)'}</span></span>
        </li>
      ))}
    </ul>
  );
}
