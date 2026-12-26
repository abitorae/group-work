-- Operator only. Set @bootstrap_username in this session after verifying ownership.
UPDATE users SET role = 'staff'
WHERE username = @bootstrap_username AND role = 'reader'
  AND NOT EXISTS (SELECT 1 FROM users WHERE role IN ('staff', 'admin'));
