# Title: Miniforge.ai
# Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
# Licensed under the Apache License, Version 2.0.
use strict;
use warnings;
use Fcntl qw(O_RDONLY O_NOFOLLOW S_ISDIR);
use constant REFUSED => 64;
use constant NULL_DEVICE => '/dev/null';
use constant RECORD_PEER => 'ai.miniforge.file-durability.boundary.record-peer';
my %entrypoints = (
    'ai.miniforge.file-durability.boundary.anchored-probe-peer' => 1,
    'ai.miniforge.file-durability.boundary.lock-peer' => 3,
    RECORD_PEER() => 1
);
@ARGV >= 8 or exit REFUSED;
my ($path, $expected_device, $expected_inode, $runtime, $executable, $classpath, $entry, @arguments) = @ARGV;
exists($entrypoints{$entry}) && @arguments == $entrypoints{$entry} or exit REFUSED;
$expected_device =~ /\A[0-9]+\z/ && $expected_inode =~ /\A[0-9]+\z/ or exit REFUSED;
$runtime eq 'jvm' || $runtime eq 'babashka' or exit REFUSED;
sysopen(my $root, $path, O_RDONLY | O_NOFOLLOW) or exit REFUSED;
my ($device, $inode, $mode) = stat($root);
defined($mode) && S_ISDIR($mode) or exit REFUSED;
$device eq $expected_device && $inode eq $expected_inode or exit REFUSED;
chdir($root) or exit REFUSED;
$| = 1;
print STDOUT "$device $inode\n" or exit REFUSED;
if ($entry ne RECORD_PEER) {
    close(STDOUT) or exit REFUSED;
    open(STDOUT, '>', NULL_DEVICE) or exit REFUSED;
}
my $received = sysread(STDIN, my $acknowledgement, 1);
defined($received) && $received == 1 && $acknowledgement eq '1' or exit REFUSED;
if ($entry ne RECORD_PEER) {
    close(STDIN) or exit REFUSED;
    open(STDIN, '<', NULL_DEVICE) or exit REFUSED;
}
close($root) or exit REFUSED;
my @prefix = $runtime eq 'jvm' ? ('clojure.main', '-m') : ('-m');
exec $executable, '-Dsun.nio.fs.chdirAllowed=false', '-cp', $classpath, @prefix, $entry, @arguments;
exit REFUSED;
