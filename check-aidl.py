#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Checks the vendor interfaces declared in aidl/ against the libraries on the phone.

Usage: check-aidl.py LLVM_OBJDUMP AIDL_DIR LIBRARY...
Compares name, number and argument types of every declared call with the vendor's
vendor.mediatek.hardware.mtkradioex.*-V1-ndk.so. Exits with 1 if anything differs.
"""
import pathlib
import re
import subprocess
import sys

TYPES = [
    (r'aidl::(?:\w+::)*', ''),
    (r'std::__1::basic_string<char, std::__1::char_traits<char>, std::__1::allocator<char>>',
     'String'),
    (r'std::__1::vector<(\w+), std::__1::allocator<\w+>>', r'\1[]'),
    (r'std::__1::shared_ptr<(\w+)>', r'\1'),
    (r' const&', ''),
    (r'\bbool\b', 'boolean'),
    (r'\bRadioIndicationType\b', 'int'),
]


def vendor_calls(objdump, library):
    text = subprocess.run([objdump, '-d', '--demangle', '--no-show-raw-insn', library],
                          check=True, capture_output=True, text=True).stdout
    proxy = r'^[0-9a-f]+ <aidl::[^\n]*?::Bp(\w+)::(\w+)\(([^\n]*)\)>:\n(.*?)(?=^\n|\Z)'
    for interface, name, types, body in re.findall(proxy, text, re.S | re.M):
        before = body.split('AIBinder_transact')[0]
        codes = re.findall(r'mov\s+w1, #(0x[0-9a-f]+|\d+)', before)
        for pattern, plain in TYPES:
            types = re.sub(pattern, plain, types)
        if codes:
            # The compiler has added FIRST_CALL_TRANSACTION, 1, to the number in the AIDL file.
            yield ('I' + interface, name), (int(codes[-1], 0) - 1, types)


def declared_calls(folder):
    for path in sorted(folder.rglob('I*.aidl')):
        text = re.sub(r'/\*.*?\*/|//[^\n]*', '', path.read_text(), flags=re.S)
        for name, arguments, code in re.findall(
                r'void\s+(\w+)\s*\((.*?)\)\s*=\s*(\d+)\s*;', text, re.S):
            types = [argument.split()[-2] for argument in arguments.split(',') if argument.strip()]
            yield (path.stem, name), (int(code), ', '.join(types))


def main():
    objdump, folder, *libraries = sys.argv[1:]
    vendor = {}
    for library in libraries:
        vendor.update(vendor_calls(objdump, library))
    declared = list(declared_calls(pathlib.Path(folder)))
    differ = [(call, here, vendor.get(call)) for call, here in declared if here != vendor.get(call)]
    for call, here, there in differ:
        print('.'.join(call), 'declared', here, 'vendor', there)
    print(f'{len(declared)} declared, {len(differ)} differ')
    sys.exit(1 if differ or not declared else 0)


main()
