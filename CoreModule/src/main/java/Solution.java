import java.util.*;


 class TreeNode {
    int val = 0;
    TreeNode left = null;
    TreeNode right = null;
    public TreeNode(int val) {
      this.val = val;
    }
  }


public class Solution {
    /**
     * 代码中的类名、方法名、参数名已经指定，请勿修改，直接返回方法规定的值即可
     *
     *
     * @param root TreeNode类
     * @return int整型ArrayList<ArrayList<>>
     */
    public Map<Integer, List<Integer>> res;

    public void achieveRes (TreeNode root, int level){
        if (root != null){
            if (res.containsKey(level)){
                List<Integer> tempRes = res.get(level);
                tempRes.add(root.val);
                res.put(level, tempRes);
            } else {
                List<Integer> tempRes = new ArrayList<>();
                tempRes.add(root.val);
                res.put(level, tempRes);
            }
            achieveRes(root.left, level++);
            achieveRes(root.right, level++);
        }
        return;
    }
    public ArrayList<ArrayList<Integer>> levelOrder (TreeNode root) {
        // write code here
        achieveRes(root, 0);

        System.out.println(res);
        return null;
    }
}