# Symbol Database and Scanner

## Notes

1. Scan for initial candidates using symbol hash
2. Filter out not-viable candidates (e.g. if they call invalid memory)
3. Resolve a candidate if it is the only one for that address and is at least a minimum size
4. Resolve an address if there are multiple candidates whose binary is the same

If a symbol has been resolved:
- Resolve its dependencies
- If it is global, remove all other instances that refer to the same symbol.
  (Required: a mapping from name to all instances referring to that name)
  (Check after each removal: has address only one instance left?)
- If it is global, remove all symbol instances that point to different instances of this symbol.
  (Required: a mapping from a symbol instance to all its dependents)
  (Check after each removal: has address only one instance left?)
- Try to resolve its successor if it's the same library
- Try to resolve its predecessor if it's the same library

If an address has only one instance left:
- If it is larger than the minimum size, resolve it