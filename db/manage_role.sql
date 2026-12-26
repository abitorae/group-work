-- Operator only. Set @role_username and @new_role in this session after bootstrap.
UPDATE users SET role = @new_role
WHERE username = @role_username AND BINARY @new_role IN ('reader', 'staff', 'admin')
  AND EXISTS (SELECT 1 FROM users WHERE role IN ('staff', 'admin'));
